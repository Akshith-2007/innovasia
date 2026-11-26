// Kisan Cold Link — ESP32 chamber node (ADR-024)
//
// Sensors (same wiring as the original sketch):
//   DHT11   on GPIO 4  -> chamber air temperature + humidity
//   DS18B20 on GPIO 5  -> cooling system (water loop) temperature
//   Pump relay/driver on PUMP_PIN (set below)
//
// Every 5 s it POSTs readings to the backend and GETs the pump state it should apply.
// The backend decides ON/OFF (manual from the admin portal, or its auto thermostat).
// FAIL-SAFE (ADR-034/039): as soon as a request to the backend fails (no wait), the ESP32 runs the pump itself,
// 10 s ON / 5 s OFF (demo timing), only while the chamber is above FAILSAFE_UPPER_C, and never while the
// cooling-system water is not colder than the chamber.
// When the backend is back it reports how long it ran in fail-safe and follows the backend again.
//
// Libraries: "DHT sensor library" (Adafruit), "OneWire", "DallasTemperature". WiFi/HTTPClient come with the ESP32 core.

#include <WiFi.h>
#include <HTTPClient.h>
#include <ESPmDNS.h>
#include <ArduinoOTA.h>  // Wi-Fi uploads: after one cable upload, use Tools > Port > "kisan-cold-link at ..."
#include <DHT.h>
#include <OneWire.h>
#include <DallasTemperature.h>

// ---------- EDIT THESE ----------
const char* WIFI_SSID     = "Khaansar";      // 2.4 GHz network; ESP32 cannot join 5 GHz
const char* WIFI_PASSWORD = "password";
// Must equal DEVICE_KEY in backend/.env
const char* DEVICE_KEY    = "1cdcef0e9b2ecc5238db384a6566ef94";
// Laptop running the backend (its Wi-Fi IP). Start the backend with: API_HOST=0.0.0.0 API_PORT=8000 bash dev.sh
const char* BACKEND_URL   = "http://10.153.173.77:8000/api/v1";

// Pump output: the GPIO wired to your relay / motor driver input.
#define PUMP_PIN 18
// Most relay modules switch ON when their input is LOW. Set true for those; false if HIGH = ON.
const bool PUMP_ACTIVE_LOW = false;
// ---------------------------------

// Wi-Fi (OTA) upload name and password; Arduino IDE asks for the password on the first network upload.
const char* OTA_HOSTNAME = "kisan-cold-link";
const char* OTA_PASSWORD = "kisan123";

#define DHT_PIN 4
#define DHT_TYPE DHT11
#define DS18B20_PIN 5

const unsigned long SEND_INTERVAL_MS = 5000;
const unsigned long POLL_INTERVAL_MS = 5000;
const unsigned long HTTP_TIMEOUT_MS  = 4000;
const unsigned long HTTP_TIMEOUT_FAILSAFE_MS = 800;  // short tries while in fail-safe so the pump timing stays exact
const unsigned long FAILSAFE_ON_MS    = 10UL * 1000;       // pump ON phase  (demo: 10 s)
const unsigned long FAILSAFE_OFF_MS   = 5UL * 1000;        // pump OFF phase (demo: 5 s rest)
// The backend's upper chamber limit, kept on the device because the backend is unreachable in fail-safe.
// Keep it equal to the "Upper limit" set in the admin portal. Fail-safe pumps only while the chamber is above it.
const float FAILSAFE_UPPER_C = 25.0;

DHT dht(DHT_PIN, DHT_TYPE);
OneWire oneWire(DS18B20_PIN);
DallasTemperature ds18b20(&oneWire);

bool motorState = false;
unsigned long lastBackendOk = 0;    // millis() of the last successful backend reply
bool backendDown = false;           // set by any failed request: fail-safe starts at once, no wait
bool failsafe = false;
unsigned long failsafeStart = 0;
unsigned long pendingFailsafeS = 0; // reported to the backend once it is reachable again
float lastAir = NAN;                // latest readings, reused by the fast fail-safe check
float lastWater = DEVICE_DISCONNECTED_C;
unsigned long lastFailsafeCheck = 0;
unsigned long lastSend = 0;
unsigned long lastPoll = 2500;  // offset so send and poll don't run in the same loop

void writePump(bool on) {
  digitalWrite(PUMP_PIN, (on != PUMP_ACTIVE_LOW) ? HIGH : LOW);
}

void setPump(bool on) {
  if (on != motorState) {
    motorState = on;
    writePump(on);
    Serial.println(on ? "PUMP: ON" : "PUMP: OFF");
  }
}

// Boot: wait up to 15 s for Wi-Fi once. Afterwards reconnection happens in the background (never blocks the loop,
// so the fail-safe pump timing keeps running while Wi-Fi is down).
void connectWifi() {
  WiFi.mode(WIFI_STA);
  WiFi.setAutoReconnect(true);
  Serial.print("Connecting to Wi-Fi");
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
  unsigned long start = millis();
  while (WiFi.status() != WL_CONNECTED && millis() - start < 15000) {
    delay(500);
    Serial.print(".");
  }
  Serial.println(WiFi.status() == WL_CONNECTED ? "\nWi-Fi connected, IP: " + WiFi.localIP().toString()
                                                : "\nWi-Fi not connected yet; retrying in the background");
}

unsigned long lastWifiRetry = 0;
void keepWifi() {
  if (WiFi.status() == WL_CONNECTED || millis() - lastWifiRetry < 10000) return;
  lastWifiRetry = millis();
  Serial.println("Wi-Fi down, retrying in the background");
  WiFi.reconnect();
}

unsigned long httpTimeout() { return failsafe ? HTTP_TIMEOUT_FAILSAFE_MS : HTTP_TIMEOUT_MS; }

// The backend replies {"pump_on": true|false, ...}; a tiny search avoids a JSON library.
void backendOk() {
  lastBackendOk = millis();
  backendDown = false;
  if (failsafe) {
    failsafe = false;
    unsigned long ranS = (millis() - failsafeStart) / 1000;
    Serial.printf("Backend reachable again after %lu s of fail-safe\n", ranS);
    if (ranS >= 10) pendingFailsafeS = ranS;  // a short Wi-Fi blip is not worth an alert call
  }
}

void applyCommand(const String& body) {
  if (body.indexOf("\"pump_on\":true") >= 0) setPump(true);
  else if (body.indexOf("\"pump_on\":false") >= 0) setPump(false);
}

String jsonNumber(float v) {
  return isnan(v) ? String("null") : String(v, 2);
}

void sendTelemetry(float airTemp, float humidity, float waterTemp) {
  String body = "{\"chamber_temp_c\":" + jsonNumber(airTemp) +
                ",\"humidity_pct\":" + jsonNumber(humidity) +
                ",\"coil_temp_c\":" + (waterTemp == DEVICE_DISCONNECTED_C ? String("null") : jsonNumber(waterTemp)) +
                ",\"pump_on\":" + (motorState ? "true" : "false") +
                ",\"uptime_s\":" + String(millis() / 1000) +
                (pendingFailsafeS > 0 ? ",\"failsafe_s\":" + String(pendingFailsafeS) : String("")) + "}";
  HTTPClient http;
  http.setTimeout(httpTimeout());
  http.setConnectTimeout(httpTimeout());
  http.begin(String(BACKEND_URL) + "/device/telemetry");
  http.addHeader("Content-Type", "application/json");
  http.addHeader("X-Device-Key", DEVICE_KEY);
  int code = http.POST(body);
  if (code == 200) {
    pendingFailsafeS = 0;  // reported
    backendOk();
    applyCommand(http.getString());
  }
  else {
    backendDown = true;  // no wait: fail-safe takes over immediately
    Serial.printf("Telemetry failed (HTTP %d)\n", code);
  }
  http.end();
}

void pollCommand() {
  HTTPClient http;
  http.setTimeout(httpTimeout());
  http.setConnectTimeout(httpTimeout());
  http.begin(String(BACKEND_URL) + "/device/command");
  http.addHeader("X-Device-Key", DEVICE_KEY);
  int code = http.GET();
  if (code == 200) {
    backendOk();
    applyCommand(http.getString());
  }
  else {
    backendDown = true;
    Serial.printf("Command poll failed (HTTP %d)\n", code);
  }
  http.end();
}

// Fail-safe pump control: timed cycle, but cooling water must be colder than the chamber to pump.
// If either sensor fails the cycle continues (cooling matters more than the comparison).
void runFailsafe(float airTemp, float waterTemp) {
  if (!failsafe) {
    failsafe = true;
    failsafeStart = millis();
    Serial.println("FAIL-SAFE: backend unreachable, running local pump cycle");
  }
  unsigned long phase = (millis() - failsafeStart) % (FAILSAFE_ON_MS + FAILSAFE_OFF_MS);
  bool want = phase < FAILSAFE_ON_MS;
  if (want && !isnan(airTemp) && airTemp <= FAILSAFE_UPPER_C) {
    want = false;  // chamber already below the limit: rest, save the PCM and power
  }
  bool sensorsOk = !isnan(airTemp) && waterTemp != DEVICE_DISCONNECTED_C;
  if (want && sensorsOk && waterTemp >= airTemp) {
    want = false;  // pumping warmer water would heat the chamber
  }
  if (want != motorState) {
    Serial.printf("FAIL-SAFE: chamber %.1f C, limit %.1f C, cooling %.1f C -> pump %s\n",
                  airTemp, FAILSAFE_UPPER_C, waterTemp, want ? "ON" : "OFF");
  }
  setPump(want);
}

void setup() {
  Serial.begin(115200);
  writePump(false);          // set the level before enabling the output so the pump never blips on at boot
  pinMode(PUMP_PIN, OUTPUT);
  writePump(false);
  dht.begin();
  ds18b20.begin();
  Serial.println("\n=== Kisan Cold Link (Wi-Fi) ===");
  connectWifi();
  setupOta();
}

void setupOta() {
  ArduinoOTA.setHostname(OTA_HOSTNAME);
  ArduinoOTA.setPassword(OTA_PASSWORD);
  ArduinoOTA.onStart([]() {
    setPump(false);  // never leave the pump running while the firmware is replaced
    Serial.println("OTA: update starting, pump OFF");
  });
  ArduinoOTA.onEnd([]() { Serial.println("OTA: done, rebooting"); });
  ArduinoOTA.onError([](ota_error_t e) { Serial.printf("OTA error %u\n", e); });
  ArduinoOTA.begin();
  Serial.printf("OTA ready: %s.local (%s)\n", OTA_HOSTNAME, WiFi.localIP().toString().c_str());
}

void loop() {
  ArduinoOTA.handle();  // listen for Wi-Fi uploads
  unsigned long now = millis();

  if (now - lastSend >= SEND_INTERVAL_MS) {
    lastSend = now;
    float humidity = dht.readHumidity();
    float airTemp = dht.readTemperature();
    ds18b20.requestTemperatures();
    float waterTemp = ds18b20.getTempCByIndex(0);

    Serial.printf("Chamber %.1f C | Humidity %.0f %% | Coil %.1f C | Pump %s\n",
                  airTemp, humidity, waterTemp, motorState ? "ON" : "OFF");
    lastAir = airTemp;
    lastWater = waterTemp;
    keepWifi();
    if (WiFi.status() == WL_CONNECTED) sendTelemetry(airTemp, humidity, waterTemp);
    else backendDown = true;  // no Wi-Fi = no backend
  }

  // Fail-safe timing is checked every 0.5 s so the 10 s ON phase is accurate (readings refresh every 5 s).
  if (millis() - lastFailsafeCheck >= 500) {
    lastFailsafeCheck = millis();
    if (backendDown) runFailsafe(lastAir, lastWater);
  }

  if (now - lastPoll >= POLL_INTERVAL_MS) {
    lastPoll = now;
    if (WiFi.status() == WL_CONNECTED) pollCommand();
    else backendDown = true;
  }
}

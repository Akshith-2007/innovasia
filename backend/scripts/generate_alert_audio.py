"""Generate the fixed storage-admin alert clips once (ADR-034) and write them into the Android app.

    python -m scripts.generate_alert_audio            # needs AZURE_SPEECH_KEY/REGION (or falls back to Edge TTS)

The app plays these bundled files every time; no voice service is needed when an alert fires.
Live numbers are shown on screen, never spoken from these clips.
"""

from __future__ import annotations

from pathlib import Path

from app.services import tts

OUT = Path(__file__).resolve().parents[2] / "android" / "app" / "src" / "main" / "res" / "raw"

CLIPS: dict[str, dict[str, str]] = {
    "chamber_hot": {
        "hi": "बाबाई, मैं रैतन्ना बोल रहा हूँ। ज़रूरी बात है। कोल्ड स्टोरेज कमरे का तापमान आपकी तय सीमा से ऊपर चला गया है। ऐसा कीजिए। एक, देखिए पंप चालू है या नहीं, बंद हो तो चालू कीजिए। दो, देखिए PCM ब्लॉक जमे हुए हैं या नहीं, पिघल गए हों तो बदल दीजिए। तीन, ठंडे पानी की टंकी में बर्फ़ डालिए। जल्दी ठंडा करने के लिए बर्फ़ के साथ थोड़ा नमक मिलाइए। चार, देखिए दरवाज़े ठीक से बंद हैं और पाइप व कनेक्शन से रिसाव तो नहीं हो रहा। बिना ज़रूरत दरवाज़ा मत खोलिए। तापमान कम न हुआ तो मैं फिर फ़ोन करूँगा।",
        "kn": "ಬಾಬಾಯ್, ನಾನು ರೈತಣ್ಣ. ತುರ್ತು ವಿಷಯ. ಕೋಲ್ಡ್ ಸ್ಟೋರೇಜ್ ಕೊಠಡಿಯ ತಾಪಮಾನ ನೀವು ಇಟ್ಟ ಮಿತಿಯನ್ನು ದಾಟಿದೆ. ಹೀಗೆ ಮಾಡಿ. ಒಂದು, ಪಂಪ್ ಆನ್ ಇದೆಯೇ ನೋಡಿ, ಇಲ್ಲದಿದ್ದರೆ ಆನ್ ಮಾಡಿ. ಎರಡು, PCM ಬ್ಲಾಕ್‌ಗಳು ಗಟ್ಟಿಯಾಗಿ ಹೆಪ್ಪುಗಟ್ಟಿವೆಯೇ ನೋಡಿ, ಕರಗಿದ್ದರೆ ಬದಲಿಸಿ. ಮೂರು, ತಂಪು ನೀರಿನ ಟ್ಯಾಂಕ್‌ಗೆ ಐಸ್ ಹಾಕಿ. ಬೇಗ ತಣ್ಣಗಾಗಲು ಐಸ್ ಜೊತೆ ಸ್ವಲ್ಪ ಉಪ್ಪು ಸೇರಿಸಿ. ನಾಲ್ಕು, ಬಾಗಿಲುಗಳು ಚೆನ್ನಾಗಿ ಮುಚ್ಚಿವೆಯೇ, ಪೈಪ್ ಮತ್ತು ಸಂಪರ್ಕಗಳು ಸೋರುತ್ತಿವೆಯೇ ನೋಡಿ. ಅನಗತ್ಯವಾಗಿ ಬಾಗಿಲು ತೆರೆಯಬೇಡಿ. ತಾಪಮಾನ ಕಡಿಮೆಯಾಗದಿದ್ದರೆ ಮತ್ತೆ ಕರೆ ಮಾಡುತ್ತೇನೆ.",
        "te": "బాబాయ్, నేను రైతన్నను. అత్యవసర విషయం. కోల్డ్ స్టోరేజ్ గది ఉష్ణోగ్రత మీరు పెట్టిన పరిమితి దాటింది. "
              "ఇలా చేయండి. ఒకటి, పంప్ ఆన్‌లో ఉందో చూడండి, లేకపోతే ఆన్ చేయండి. "
              "రెండు, PCM బ్లాక్స్ గడ్డకట్టి ఉన్నాయో చూడండి, కరిగిపోయి ఉంటే మార్చండి. "
              "మూడు, చల్లదనం నీటి ట్యాంక్‌లో ఐస్ వేయండి. త్వరగా చల్లబడాలంటే ఐస్‌తో పాటు కొంచెం ఉప్పు కలపండి. "
              "నాలుగు, తలుపులు గట్టిగా మూసి ఉన్నాయో, పైపులు, కనెక్షన్లు లీక్ అవుతున్నాయో చూడండి. "
              "అనవసరంగా తలుపు తెరవకండి. ఉష్ణోగ్రత తగ్గకపోతే మళ్లీ కాల్ చేస్తాను బాబాయ్.",
        "en": "This is Raithanna with an urgent alert. The cold storage chamber is warmer than your limit. "
              "Here is what to do. One, check the pump is on, and turn it on if it is off. "
              "Two, check the PCM blocks are frozen, and replace them if they have melted. "
              "Three, add ice to the cooling water tank. For faster cooling, mix a little salt with the ice. "
              "Four, make sure the doors are shut tight, and check the pipes and connections for leaks. "
              "Avoid opening the door. If the temperature does not come down, I will call you again.",
    },
    "cooling_fault": {
        "hi": "बाबाई, मैं रैतन्ना बोल रहा हूँ। ज़रूरी बात है। पंप चल रहा है लेकिन ठंडा करने वाला पानी कमरे से ज़्यादा गर्म है। ऐसे पंप चलाने से कमरा और गर्म होगा। ऐसा कीजिए। एक, तुरंत पंप बंद कीजिए। दो, पानी की टंकी में बर्फ़ डालिए, जल्दी ठंडा करने के लिए नमक मिलाइए। तीन, देखिए PCM ब्लॉक जमे हुए हैं या नहीं। चार, पानी कमरे से ठंडा होने के बाद ही पंप फिर चालू कीजिए। पाइप और कनेक्शन भी एक बार देख लीजिए।",
        "kn": "ಬಾಬಾಯ್, ನಾನು ರೈತಣ್ಣ. ತುರ್ತು ವಿಷಯ. ಪಂಪ್ ನಡೆಯುತ್ತಿದೆ ಆದರೆ ತಂಪು ನೀರು ಕೊಠಡಿಗಿಂತ ಬಿಸಿಯಾಗಿದೆ. ಹೀಗೆ ಪಂಪ್ ನಡೆಸಿದರೆ ಕೊಠಡಿ ಇನ್ನಷ್ಟು ಬಿಸಿಯಾಗುತ್ತದೆ. ಹೀಗೆ ಮಾಡಿ. ಒಂದು, ಕೂಡಲೇ ಪಂಪ್ ನಿಲ್ಲಿಸಿ. ಎರಡು, ನೀರಿನ ಟ್ಯಾಂಕ್‌ಗೆ ಐಸ್ ಹಾಕಿ, ಬೇಗ ತಣ್ಣಗಾಗಲು ಉಪ್ಪು ಸೇರಿಸಿ. ಮೂರು, PCM ಬ್ಲಾಕ್‌ಗಳು ಹೆಪ್ಪುಗಟ್ಟಿವೆಯೇ ನೋಡಿ. ನಾಲ್ಕು, ನೀರು ಕೊಠಡಿಗಿಂತ ತಣ್ಣಗಾದ ನಂತರವೇ ಪಂಪ್ ಮತ್ತೆ ಆನ್ ಮಾಡಿ. ಪೈಪ್ ಮತ್ತು ಸಂಪರ್ಕಗಳನ್ನೂ ಒಮ್ಮೆ ನೋಡಿ.",
        "te": "బాబాయ్, నేను రైతన్నను. అత్యవసర విషయం. పంప్ నడుస్తోంది కానీ చల్లదనం నీరు గది కంటే వేడిగా ఉంది. "
              "ఇలా పంప్ నడిపితే గది ఇంకా వేడెక్కుతుంది. ఇలా చేయండి. ఒకటి, వెంటనే పంప్ ఆపండి. "
              "రెండు, నీటి ట్యాంక్‌లో ఐస్ వేయండి, త్వరగా చల్లబడాలంటే ఐస్‌తో పాటు ఉప్పు కలపండి. "
              "మూడు, PCM బ్లాక్స్ గడ్డకట్టి ఉన్నాయో చూడండి. "
              "నాలుగు, నీరు గది కంటే చల్లబడిన తర్వాతే పంప్ మళ్లీ ఆన్ చేయండి. పైపులు, కనెక్షన్లు కూడా ఒకసారి చూడండి.",
        "en": "This is Raithanna with an urgent alert. The pump is running, but the cooling water is warmer than the chamber, "
              "so pumping is heating the chamber. Here is what to do. One, switch the pump off now. "
              "Two, add ice to the water tank, and mix in some salt for faster cooling. "
              "Three, check the PCM blocks are frozen. "
              "Four, switch the pump back on only after the water is colder than the chamber. Also check the pipes and connections.",
    },
    "offline": {
        "hi": "बाबाई, मैं रैतन्ना बोल रहा हूँ। कोल्ड स्टोरेज मशीन से जानकारी आना बंद हो गई है। घबराइए मत, तब तक मशीन खुद पंप चलाएगी। ऐसा कीजिए। एक, देखिए मशीन में बिजली है या नहीं। दो, देखिए वाई-फ़ाई राउटर चालू है या नहीं। तीन, ज़रूरत हो तो मशीन को एक बार बंद करके चालू कीजिए। चार, तब तक थर्मामीटर से कमरे का तापमान देखिए, गर्म हो तो पानी की टंकी में बर्फ़ डालिए।",
        "kn": "ಬಾಬಾಯ್, ನಾನು ರೈತಣ್ಣ. ಕೋಲ್ಡ್ ಸ್ಟೋರೇಜ್ ಸಾಧನದಿಂದ ಮಾಹಿತಿ ಬರುತ್ತಿಲ್ಲ. ಗಾಬರಿ ಬೇಡ, ಅಲ್ಲಿಯವರೆಗೆ ಸಾಧನ ತಾನೇ ಪಂಪ್ ನಡೆಸುತ್ತದೆ. ಹೀಗೆ ಮಾಡಿ. ಒಂದು, ಸಾಧನಕ್ಕೆ ವಿದ್ಯುತ್ ಇದೆಯೇ ನೋಡಿ. ಎರಡು, ವೈಫೈ ರೌಟರ್ ಆನ್ ಇದೆಯೇ ನೋಡಿ. ಮೂರು, ಬೇಕಿದ್ದರೆ ಸಾಧನವನ್ನು ಒಮ್ಮೆ ಆಫ್ ಮಾಡಿ ಆನ್ ಮಾಡಿ. ನಾಲ್ಕು, ಅಲ್ಲಿಯವರೆಗೆ ಥರ್ಮಾಮೀಟರ್‌ನಿಂದ ಕೊಠಡಿಯ ತಾಪಮಾನ ನೋಡಿ, ಬಿಸಿಯಾಗಿದ್ದರೆ ನೀರಿನ ಟ್ಯಾಂಕ್‌ಗೆ ಐಸ್ ಹಾಕಿ.",
        "te": "బాబాయ్, నేను రైతన్నను. కోల్డ్ స్టోరేజ్ పరికరం నుండి సమాచారం రావడం లేదు. "
              "కంగారు పడకండి, ఈలోగా పరికరం సొంతంగా పంప్ నడుపుతుంది. ఇలా చేయండి. "
              "ఒకటి, పరికరానికి కరెంట్ ఉందో చూడండి. రెండు, వై-ఫై రౌటర్ ఆన్‌లో ఉందో చూడండి. "
              "మూడు, అవసరమైతే పరికరాన్ని ఒకసారి ఆఫ్ చేసి ఆన్ చేయండి. "
              "నాలుగు, అప్పటివరకు గది ఉష్ణోగ్రతను థర్మామీటర్‌తో చూసి, అవసరమైతే నీటి ట్యాంక్‌లో ఐస్ వేయండి.",
        "en": "This is Raithanna. The cold storage device has stopped sending data. "
              "Don't worry, the device runs the pump on its own meanwhile. Here is what to do. "
              "One, check the device has power. Two, check the Wi-Fi router is on. "
              "Three, if needed, switch the device off and on again. "
              "Four, until then, check the chamber with a thermometer and add ice to the water tank if it is warm.",
    },
    "failsafe": {
        "hi": "बाबाई, मैं रैतन्ना बोल रहा हूँ। सर्वर न मिलने पर मशीन ने खुद पंप चलाया। अब फिर से जुड़ गई है। एक बार कमरे का तापमान, PCM ब्लॉक और पानी की टंकी में बर्फ़ देख लीजिए।",
        "kn": "ಬಾಬಾಯ್, ನಾನು ರೈತಣ್ಣ. ಸರ್ವರ್ ಸಿಗದಿದ್ದಾಗ ಸಾಧನ ತಾನೇ ಪಂಪ್ ನಡೆಸಿತು. ಈಗ ಮತ್ತೆ ಸಂಪರ್ಕವಾಗಿದೆ. ಒಮ್ಮೆ ಕೊಠಡಿಯ ತಾಪಮಾನ, PCM ಬ್ಲಾಕ್‌ಗಳು ಮತ್ತು ನೀರಿನ ಟ್ಯಾಂಕ್‌ನಲ್ಲಿ ಐಸ್ ಇದೆಯೇ ನೋಡಿ.",
        "te": "బాబాయ్, నేను రైతన్నను. సర్వర్ అందుబాటులో లేనప్పుడు పరికరం సొంతంగా పంప్ నడిపింది. "
              "ఇప్పుడు మళ్లీ కనెక్ట్ అయింది. ఒకసారి గది ఉష్ణోగ్రత, PCM బ్లాక్స్, నీటి ట్యాంక్‌లో ఐస్ ఉందో చూడండి.",
        "en": "This is Raithanna. While the server was unreachable, the device ran the pump on its own. "
              "It is connected again. Please check the chamber temperature, the PCM blocks, and the ice in the water tank.",
    },
}


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    provider = tts.provider()
    for kind, langs in CLIPS.items():
        for lang, text in langs.items():
            data = provider.synthesize(text, lang)  # type: ignore[arg-type]
            path = OUT / f"alert_{kind}_{lang}.mp3"
            path.write_bytes(data)
            print(f"{path.name}: {len(data)} bytes ({provider.name}, {provider.voice(lang)})")  # type: ignore[arg-type]


if __name__ == "__main__":
    main()

import { screen, waitFor } from "@testing-library/react";
import { afterEach, describe, expect, it } from "vitest";

import { PriceHistoryChart } from "@/components/charts/PriceHistoryChart";
import { ErrorState, SourceNote } from "@/components/layout/States";
import { ForecastPanel } from "@/components/market/ForecastPanel";
import { PriceCards } from "@/components/market/PriceCards";
import { formatPrice } from "@/lib/utils";
import { ApiError } from "@/services/api";
import { renderWithProviders, stubFetch } from "@/test/render";

const SEL = { state: "S", district: "D", market: "M", commodity: "C", varietyGrade: "", start: "", end: "" };

afterEach(() => vi.unstubAllGlobals());

describe("formatting", () => {
  it("never invents a value for missing prices", () => {
    expect(formatPrice(null)).toBe("—");
    expect(formatPrice(undefined)).toBe("—");
    expect(formatPrice(1234)).toBe("₹1,234");
  });
});

describe("ErrorState", () => {
  it("shows the API message and a setup hint", () => {
    renderWithProviders(<ErrorState error={new ApiError("market_prices.parquet missing", "data_unavailable", 503)} />);
    expect(screen.getByRole("alert")).toHaveTextContent("market_prices.parquet missing");
    expect(screen.getByRole("alert")).toHaveTextContent("Official data has not been imported yet");
  });
});

describe("SourceNote", () => {
  it("labels stored data as stored, not live", () => {
    renderWithProviders(
      <SourceNote source={{ dataset: "agmarknet", name: "AGMARKNET", live: false, cached: true, observation_range: ["2024-01-01", "2024-02-01"] }} />,
    );
    expect(screen.getByText("Stored official data")).toBeInTheDocument();
    expect(screen.queryByText(/Live/)).not.toBeInTheDocument();
  });
});

describe("PriceCards", () => {
  it("shows an error and no prices when the backend is unreachable", async () => {
    vi.stubGlobal("fetch", vi.fn(async () => Promise.reject(new TypeError("Failed to fetch"))));
    renderWithProviders(<PriceCards selection={SEL} />);
    await waitFor(() => expect(screen.getByRole("alert")).toBeInTheDocument());
    expect(screen.getByRole("alert")).toHaveTextContent("not reachable");
    expect(screen.queryByTestId("price-card")).toBeNull();
    expect(document.body.textContent).not.toMatch(/₹\d/);
  });

  it("renders source-tagged cards and the live-fallback notice", async () => {
    stubFetch(() => ({
      body: {
        data: [{ state: "S", district: "D", market: "M", commodity: "C", variety: "V", grade: "FAQ", arrival_date: "2024-03-01", min_price: 900, max_price: 1100, modal_price: 1000, price_unit: "INR/quintal" }],
        source: { dataset: "agmarknet", name: "AGMARKNET", live: false, cached: true },
        meta: { live_error: { code: "not_configured", message: "DATA_GOV_API_KEY is not configured." } },
      },
    }));
    renderWithProviders(<PriceCards selection={SEL} />);
    expect(await screen.findByTestId("price-card")).toHaveTextContent("₹1,000");
    expect(screen.getByTestId("price-card")).toHaveTextContent("1 Mar 2024");
    expect(screen.getByRole("status")).toHaveTextContent("Showing the latest stored observations instead");
  });
});

describe("ForecastPanel", () => {
  it("explains insufficient data instead of showing a number", async () => {
    stubFetch(() => ({
      status: 422,
      body: { error: { code: "insufficient_data", message: "This series did not have enough official history", details: {} } },
    }));
    renderWithProviders(<ForecastPanel selection={SEL} />);
    await waitFor(() => expect(screen.getAllByRole("alert")[0]).toHaveTextContent("not have enough official history"));
    expect(screen.queryByTestId("forecast-result")).toBeNull();
    expect(document.body.textContent).not.toMatch(/₹\d/);
  });

  it("shows a forecast for each of the next 7 days", async () => {
    // TEST VALUES: shape of /decision/forecast-daily
    const today = new Date();
    const iso = (k: number) => new Date(today.getTime() + k * 86_400_000).toISOString().slice(0, 10);
    stubFetch((path) =>
      path.startsWith("/decision/forecast-daily")
        ? {
            body: {
              data: {
                series: { variety: "Local", grade: "FAQ" },
                latest_observation: { date: iso(0), modal_price: 1000 },
                days: [1, 2, 3, 4, 5, 6, 7].map((k) => ({ day: k, date: iso(k), modal_price: 1000 + k * 10 })),
                starts: "today", trained: true, estimate: false, model_version: "v", data_cutoff: "2026-01-01",
                one_step_test_metrics: { mae: 1, mape: 9.3 }, interval_level: 0.8,
              },
              meta: {},
            },
          }
        : { body: { data: [], meta: {} } },
    );
    renderWithProviders(<ForecastPanel selection={SEL} />);
    const result = await screen.findByTestId("forecast-result");
    expect(result).toHaveTextContent("Next 7 days");
    expect(result).toHaveTextContent("₹1,010");
    expect(result).toHaveTextContent("₹1,070");
    expect(result).toHaveTextContent("model forecast");
    expect(result).toHaveTextContent("Typical next-day error in testing: 9.3%");
    expect(result.querySelectorAll("li")).toHaveLength(7);
  });
});

describe("PriceHistoryChart", () => {
  it("renders an accessible chart container for real rows", () => {
    renderWithProviders(
      <PriceHistoryChart
        rows={[{ state: "S", district: "D", market: "M", commodity: "C", variety: null, grade: null, arrival_date: "2024-01-01", min_price: 1, max_price: 3, modal_price: 2, price_unit: "INR/quintal" }]}
      />,
    );
    expect(screen.getByRole("img", { name: /1 observations/ })).toBeInTheDocument();
  });
});

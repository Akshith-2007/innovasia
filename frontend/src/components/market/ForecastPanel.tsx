import { useQuery } from "@tanstack/react-query";
import { Area, CartesianGrid, ComposedChart, Legend, Line, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";

import { axisProps, chartColors, inrTick } from "@/components/charts/theme";
import { EmptyState, ErrorState, LoadingBlock } from "@/components/layout/States";
import { Badge } from "@/components/ui/card";
import { type Selection, splitVariety, useHistory } from "@/hooks/useMarketData";
import { cn, formatDate, formatNumber, formatPrice } from "@/lib/utils";
import { api } from "@/services/api";

type Day = { day: number; date: string; modal_price: number; lower?: number; upper?: number };
type Daily = {
  series: { variety: string; grade: string };
  latest_observation: { date: string; modal_price: number };
  days: Day[];
  starts: "today" | "latest observation";
  trained: boolean;
  estimate: boolean;
  model_version: string;
  data_cutoff: string;
  one_step_test_metrics: { mae: number; mape: number | null } | null;
  interval_level: number | null;
};

const DAY_MS = 86_400_000;
const HISTORY_DAYS = 60;
const t = (iso: string) => new Date(`${iso}T00:00:00`).getTime();
const weekday = (iso: string) => new Date(`${iso}T00:00:00`).toLocaleDateString("en-IN", { weekday: "short" });

/** Price forecast for each of the next 7 days (ADR-037), drawn after recent recorded prices. */
export function ForecastPanel({ selection }: { selection: Selection }) {
  const ready = !!(selection.state && selection.market && selection.commodity);
  const fc = useQuery({
    queryKey: ["daily", selection.state, selection.district, selection.market, selection.commodity, selection.varietyGrade],
    queryFn: () =>
      api.post<Daily>("/decision/forecast-daily", {
        state: selection.state,
        district: selection.district || null,
        market: selection.market,
        commodity: selection.commodity,
        ...splitVariety(selection.varietyGrade),
      }),
    enabled: ready,
    retry: false,
  });
  const history = useHistory(selection);

  if (!ready) return <EmptyState>Select a mandi and commodity to see the price forecast for the next 7 days.</EmptyState>;
  if (fc.isLoading) return <LoadingBlock label="Forecasting the next 7 days" />;
  if (fc.isError) return <ErrorState error={fc.error} title="No forecast for this selection" />;
  const d = fc.data!.data;
  const latest = d.latest_observation;
  if (!d.days.length) return <EmptyState>No forecast could be produced for this selection.</EmptyState>;
  const daysOld = Math.round((Date.now() - t(latest.date)) / DAY_MS);
  const err = d.one_step_test_metrics?.mape ?? null;

  return (
    <div className="space-y-6" data-testid="forecast-result">
      {d.starts !== "today" ? (
        <p className="rounded-xl bg-amber/10 px-4 py-3 text-sm text-amber-ink" role="status">
          This mandi last reported on {formatDate(latest.date)} ({daysOld} days ago), so the 7 days below follow from that date.
        </p>
      ) : null}

      <div className="rounded-card border border-line bg-white p-4 md:p-6">
        <div className="mb-3 flex flex-wrap items-center gap-2">
          <p className="text-sm font-semibold text-charcoal">Next 7 days</p>
          {d.estimate ? <Badge tone="concept">estimate</Badge> : <Badge tone="live">model forecast</Badge>}
        </div>
        <ForecastChart latest={latest} days={d.days} history={history.data?.data ?? []} />
        <p className="mt-3 text-xs text-muted">
          Solid line: recorded modal prices. Dashed line: forecast for each day
          {d.interval_level ? `; shaded: approximate ${Math.round(d.interval_level * 100)}% range, widening each day` : ""}.
        </p>
      </div>

      <ul className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-7">
        {d.days.map((day, i) => {
          const prev = i === 0 ? latest.modal_price : d.days[i - 1].modal_price;
          const change = ((day.modal_price - prev) / prev) * 100;
          return (
            <li key={day.date} className="rounded-card border border-line bg-white p-3">
              <p className="text-xs font-semibold text-muted">
                {weekday(day.date)} · {formatDate(day.date)}
              </p>
              <p className="mt-2 font-display text-xl tabular text-forest">{formatPrice(day.modal_price)}</p>
              <p className={cn("text-xs tabular", change > 0 ? "text-forest" : change < 0 ? "text-danger" : "text-muted")}>
                {change >= 0 ? "▲" : "▼"} {formatNumber(Math.abs(change), 1)}%
              </p>
            </li>
          );
        })}
      </ul>

      <p className="text-xs text-muted">
        Latest recorded price {formatPrice(latest.modal_price)} on {formatDate(latest.date)} ({d.series.variety}) · model {d.model_version}.{" "}
        {d.estimate
          ? "This mandi was not part of model training, so these are estimates from the same model."
          : err != null
            ? `Typical next-day error in testing: ${formatNumber(err, 1)}%.`
            : ""}{" "}
        Each day builds on the previous day's forecast; weather, arrivals and policy are not modelled.
      </p>
    </div>
  );
}

function ForecastChart({ latest, days, history }: { latest: { date: string; modal_price: number }; days: Day[]; history: { arrival_date: string; modal_price: number }[] }) {
  const start = t(latest.date) - HISTORY_DAYS * DAY_MS;
  const actual = history
    .filter((r) => t(r.arrival_date) >= start && t(r.arrival_date) <= t(latest.date))
    .map((r) => ({ x: t(r.arrival_date), actual: r.modal_price }));
  // The forecast line starts at the latest recorded price so it joins the actual line.
  const future = [
    { x: t(latest.date), forecast: latest.modal_price, band: [latest.modal_price, latest.modal_price] as [number, number] },
    ...days.map((d) => ({
      x: t(d.date),
      forecast: d.modal_price,
      band: d.lower != null && d.upper != null ? ([d.lower, d.upper] as [number, number]) : undefined,
    })),
  ];
  const data = [...actual, ...future].sort((a, b) => a.x - b.x);
  return (
    <div className="h-80 w-full" role="img" aria-label="Recorded prices and the forecast for each of the next 7 days">
      <ResponsiveContainer>
        <ComposedChart data={data} margin={{ top: 8, right: 8, left: 0, bottom: 0 }}>
          <CartesianGrid stroke={chartColors.grid} vertical={false} />
          <XAxis
            dataKey="x"
            type="number"
            scale="time"
            domain={["dataMin", "dataMax"]}
            tickFormatter={(v: number) => new Date(v).toLocaleDateString("en-IN", { day: "numeric", month: "short" })}
            minTickGap={40}
            {...axisProps}
          />
          <YAxis tickFormatter={inrTick} width={56} domain={["auto", "auto"]} {...axisProps} />
          <Tooltip
            labelFormatter={(v) => formatDate(new Date(Number(v)).toISOString().slice(0, 10))}
            formatter={(v, name) => (Array.isArray(v) ? [`${formatPrice(v[0] as number)} – ${formatPrice(v[1] as number)}`, "Likely range"] : [formatPrice(v as number), name])}
            contentStyle={{ borderRadius: 12, borderColor: chartColors.grid, fontSize: 13 }}
          />
          <Legend wrapperStyle={{ fontSize: 12 }} />
          <Area dataKey="band" name="Likely range" stroke="none" fill={chartColors.band} fillOpacity={0.6} connectNulls isAnimationActive={false} />
          <Line dataKey="actual" name="Recorded price" stroke={chartColors.modal} strokeWidth={2} dot={false} connectNulls={false} isAnimationActive={false} />
          <Line dataKey="forecast" name="Forecast" stroke={chartColors.accent} strokeWidth={2} strokeDasharray="6 4" dot={{ r: 3 }} connectNulls isAnimationActive={false} />
        </ComposedChart>
      </ResponsiveContainer>
    </div>
  );
}

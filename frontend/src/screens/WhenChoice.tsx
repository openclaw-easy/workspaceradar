/**
 * The When group (scheduled actions spec §5.1), shared by the Approve dialog, the approve-all dialog and Change date: Now, the
 * week before renewal, or a date of the admin's. Every date it can hand back lies inside the window the server sent
 * (`GET /schedule-options`): the field carries the window as its `min` and `max`, and a date typed outside it is refused here,
 * so the confirm button never sends one (the server refuses it too, `DATE_OUT_OF_RANGE`).
 *
 * The options are read once per dialog (`useScheduleOptions`). While they load, and when they cannot be read, Now is the only
 * choice (plan Task 6); an annual renewal date that leaves no date says so (ruling 643).
 */
import { FormControl, FormControlLabel, FormLabel, Radio, RadioGroup, TextField, Typography } from "@mui/material";
import { type ReactNode, useId } from "react";
import { inWindow, type OptionsState, type When } from "../lib/schedule";
import {
  beforeRenewalLabel,
  DATE_LABEL,
  dateOutsideText,
  dateRangeHelp,
  NOW,
  ON_A_DATE,
  OPTIONS_LOADING,
  OPTIONS_UNAVAILABLE,
  OPTIONS_UNAVAILABLE_NO_NOW,
  RENEWAL_DATE_PASSED_TEXT,
  WHEN_LEGEND,
} from "../lib/scheduleCopy";

export interface WhenChoiceProps {
  options: OptionsState;
  value: When;
  onChange: (when: When) => void;
  /** Change date leaves Now out: Run now is its own button there. */
  offerNow: boolean;
  /** The proposal (or every listed one) is realisable at renewal under the plan now (spec §2, ruling 633). */
  offerBeforeRenewal: boolean;
  disabled?: boolean;
  /** Shown beside the date field: a suspended leaver's "Suspended on …" (spec §2), which suggests nothing. */
  context?: ReactNode;
}

export default function WhenChoice({ options, value, onChange, offerNow, offerBeforeRenewal, disabled = false, context }: WhenChoiceProps) {
  const legendId = useId();
  const fieldId = useId();
  const o = options.kind === "ok" ? options.options : null;
  const renewal = o && offerBeforeRenewal && o.beforeRenewal && inWindow(o.beforeRenewal, o) ? o.beforeRenewal : null;
  const radio = value === null ? "" : value.kind;
  const typed = value?.kind === "date" ? value.date : "";
  const outside = o !== null && typed !== "" && !inWindow(typed, o);

  const note =
    options.kind === "loading"
      ? OPTIONS_LOADING
      : options.kind === "renewalPassed"
        ? RENEWAL_DATE_PASSED_TEXT
        : options.kind === "unavailable"
          ? offerNow
            ? OPTIONS_UNAVAILABLE
            : OPTIONS_UNAVAILABLE_NO_NOW
          : null;

  return (
    <FormControl component="fieldset" disabled={disabled} sx={{ mt: 2, display: "block" }}>
      <FormLabel component="legend" id={legendId} sx={{ fontWeight: 600, color: "text.primary", "&.Mui-focused": { color: "text.primary" } }}>
        {WHEN_LEGEND}
      </FormLabel>
      <RadioGroup
        aria-labelledby={legendId}
        value={radio}
        onChange={(e) => {
          const kind = e.target.value;
          if (kind === "now") onChange({ kind: "now" });
          else if (kind === "beforeRenewal") onChange({ kind: "beforeRenewal" });
          else if (kind === "date") onChange({ kind: "date", date: typed });
        }}
      >
        {offerNow && <FormControlLabel value="now" control={<Radio size="small" />} label={NOW} />}
        {renewal && <FormControlLabel value="beforeRenewal" control={<Radio size="small" />} label={beforeRenewalLabel(renewal)} />}
        {o && <FormControlLabel value="date" control={<Radio size="small" />} label={ON_A_DATE} />}
      </RadioGroup>
      {o && value?.kind === "date" && (
        <TextField
          id={fieldId}
          type="date"
          size="small"
          label={DATE_LABEL}
          value={typed}
          onChange={(e) => onChange({ kind: "date", date: e.target.value })}
          error={outside}
          helperText={outside ? dateOutsideText(o) : dateRangeHelp(o)}
          sx={{ mt: 1, ml: { xs: 0, sm: 4 }, maxWidth: 260, width: "100%" }}
          slotProps={{
            inputLabel: { shrink: true },
            htmlInput: { min: o.earliest, max: o.latest },
          }}
        />
      )}
      {context && o && (
        <Typography component="p" variant="body2" sx={{ mt: 1, ml: { xs: 0, sm: 4 }, color: "text.secondary" }}>
          {context}
        </Typography>
      )}
      {note && (
        <Typography component="p" variant="body2" role={options.kind === "loading" ? "status" : undefined} sx={{ mt: 0.5, color: "text.secondary" }}>
          {note}
        </Typography>
      )}
    </FormControl>
  );
}

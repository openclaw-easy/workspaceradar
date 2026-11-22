/**
 * Ask Radar (spec 2026-11-20 §2): question chips under the agent's lead, each answered by code from the scan Home shows.
 * Every word of an answer is the server's (`AskText`); this file adds only the section's own words (`lib/ask.ts`).
 * Nothing here approves anything: "Review the {n} releases" opens the existing Approve all dialog over the answer's ids,
 * whose list, total, plan wording, paid gate and confirm are unchanged (Rule 8).
 */
import ExpandLessIcon from "@mui/icons-material/ExpandLess";
import ExpandMoreIcon from "@mui/icons-material/ExpandMore";
import InfoOutlinedIcon from "@mui/icons-material/InfoOutlined";
import LockOutlinedIcon from "@mui/icons-material/LockOutlined";
import { Alert, Box, Button, Card, Chip, Link, Skeleton, Stack, Typography } from "@mui/material";
import { useEffect, useId, useRef, useState } from "react";
import { Link as RouterLink, useLocation, useSearchParams } from "react-router";
import { fetchJson } from "../api/client";
import type { AskAnswerDto, AskQuestionDto, AskQuestionId, AskStepDto, Currency, PlanType } from "../api/types";
import { useBilling } from "../hooks/useBilling";
import { usePrefersReducedMotion } from "../hooks/usePrefersReducedMotion";
import {
  ANSWER_READY,
  ASK_INTRO,
  ASK_NEXT,
  CLOSE,
  CLOSE_LABEL,
  FEWER_QUESTIONS,
  HOW_COUNTED,
  LOADING_LABEL,
  LOCKED_SUFFIX,
  NEW_TAB,
  RELOAD,
  STALE_ANSWER,
  STATE_LABEL,
  TRY_AGAIN,
  allQuestions,
  andMore,
  askFailure,
  askHeading,
  askUrl,
  readExpanded,
  writeExpanded,
} from "../lib/ask";
import { isLocked } from "../lib/billing";
import { visuallyHidden } from "../styles/visuallyHidden";
import { useApproveAll } from "./ApproveAll";
import { PaidButton } from "./PaidFeature";

/** Touch targets of at least 44 px (spec §2.5). */
const TOUCH = { minHeight: 44 } as const;
const CHIP_SX = { ...TOUCH, height: "auto", py: 0.75, "& .MuiChip-label": { whiteSpace: "normal" } } as const;

/**
 * The history entries whose `?ask=` has already been brought into view in this page load. A deep link scrolls once: the section
 * mounting again on the same entry (a rescan finishing swaps Home's panel out and back) or a refreshed answer must not pull the
 * page. Module-wide on purpose: a remount loses refs, and a reload is a new page load that should scroll again.
 */
const scrolledEntries = new Set<string>();

/** A path in this app: `/x`, never `//host` or `/\host`, which a browser reads as another origin. */
function internal(href: string | null): href is string {
  return href !== null && href.startsWith("/") && !href.startsWith("//") && !href.startsWith("/\\");
}
/** The one place a CONSOLE step may send the admin (defence in depth: the server writes these). */
const CONSOLE_ORIGIN = "https://admin.google.com/";

type View = { kind: "loading" } | { kind: "ok"; answer: AskAnswerDto } | { kind: "stale" } | { kind: "error" };

export interface AskRadarProps {
  questions: AskQuestionDto[];
  /** The scan Home speaks from: every answer is about it (spec §1.1). */
  jobId: string;
  agentName: string;
  currency: Currency;
  planType: PlanType;
  pollMs: number;
  /** Something changed (an approval went in): the caller reads Home again. */
  onChanged: () => void;
}

export default function AskRadar({ questions, jobId, agentName, currency, planType, pollMs, onChanged }: AskRadarProps) {
  const [searchParams, setSearchParams] = useSearchParams();
  const asked = questions.find((x) => x.id === searchParams.get("ask")) ?? null;
  const [expanded, setExpanded] = useState(() => readExpanded() || (asked !== null && !asked.starred));
  const [attempt, setAttempt] = useState(0);
  // Keyed by what was asked, so a new question or a retry reads as loading during render.
  const key = asked ? `${asked.id}|${jobId}|${attempt}` : null;
  const [result, setResult] = useState<{ key: string; view: View } | null>(null);
  // What is on screen, for the effect to tell a fresh question (loading) from a quiet refresh of the one shown.
  const shown = useRef<{ key: string; view: View } | null>(null);
  const view: View | null = key === null ? null : result?.key === key ? result.view : { kind: "loading" };
  // Bumped after an approval through this section: the open answer is asked again, quietly (no skeleton, focus or scroll).
  const [quiet, setQuiet] = useState(0);
  const location = useLocation();
  const [live, setLive] = useState("");
  // Set by a press: the answer that arrives takes focus. A deep link only scrolls (spec §2.5).
  const pressed = useRef(false);
  const chips = useRef(new Map<AskQuestionId, HTMLElement>());
  const reduced = usePrefersReducedMotion();
  const { billing, openPlan } = useBilling();
  const locked = isLocked(billing);
  const approveAll = useApproveAll({
    available: false,
    currency,
    planType,
    locked,
    pollMs,
    onFinished: () => {
      onChanged();
      setQuiet((n) => n + 1);
    },
  });
  const toggleRef = useRef<HTMLButtonElement>(null);
  const headingId = useId();
  const chipsId = useId();
  // The answer's heading and card are found by id: a typed ref on an MUI element rendered as another tag fights its types.
  const answerId = useId();
  const cardId = useId();

  // By id, not by object: a Home refresh hands down new question objects, and must not ask again.
  const askedId = asked?.id ?? null;
  useEffect(() => {
    if (key === null || askedId === null) return;
    let cancelled = false;
    // Already showing this question's answer: a refresh after an approval. Only a good answer replaces it, unannounced.
    const refresh = shown.current?.key === key;
    fetchJson<AskAnswerDto>(askUrl(askedId, jobId)).then((r) => {
      if (cancelled) return;
      const next: View =
        r.kind === "ok" && r.value
          ? { kind: "ok", answer: r.value }
          : r.kind === "error" && r.status === 409 && r.reason === "NOT_LATEST_SCAN"
            ? { kind: "stale" }
            : { kind: "error" };
      if (refresh && next.kind !== "ok") return;
      shown.current = { key, view: next };
      setResult(shown.current);
      if (!refresh) setLive(next.kind === "ok" ? ANSWER_READY : next.kind === "stale" ? STALE_ANSWER : askFailure(agentName));
    });
    return () => {
      cancelled = true;
    };
  }, [key, askedId, jobId, agentName, quiet]);

  const arrived = view !== null && view.kind !== "loading" ? key : null;
  const entry = location.key;
  useEffect(() => {
    if (arrived === null) return;
    const firstOnEntry = !scrolledEntries.has(entry);
    scrolledEntries.add(entry);
    if (pressed.current) {
      pressed.current = false;
      document.getElementById(answerId)?.focus();
    } else if (firstOnEntry) {
      document.getElementById(cardId)?.scrollIntoView?.({ block: "start", behavior: reduced ? "auto" : "smooth" });
    }
    // Only on a new answer: `reduced` or `entry` changing alone must not scroll.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [arrived, answerId, cardId]);

  function setAsk(id: AskQuestionId | null) {
    setSearchParams(
      (current) => {
        const params = new URLSearchParams(current);
        if (id === null) params.delete("ask");
        else params.set("ask", id);
        return params;
      },
      { replace: true },
    );
  }

  function press(id: AskQuestionId) {
    const closing = asked?.id === id;
    pressed.current = !closing;
    if (!closing && !questions.find((x) => x.id === id)?.starred) setExpanded(true);
    setAsk(closing ? null : id);
  }

  function close() {
    const id = asked?.id;
    pressed.current = false;
    setAsk(null);
    const back = id ? chips.current.get(id) : undefined;
    (back ?? toggleRef.current)?.focus();
  }

  function toggle() {
    const next = !expanded;
    // Collapsing hides an unstarred question's chip: its answer closes with it, so nothing is open under a chip that is gone.
    if (!next && asked && !asked.starred) {
      pressed.current = false;
      setAsk(null);
    }
    setExpanded(next);
    writeExpanded(next);
  }

  /**
   * One of Home's own sections, on this page: brought into view when it is there. When it is not yet (still loading, or not
   * shown for this domain), the hash is set, so the section's own `useHashScroll` brings it in once it renders, and nothing
   * more happens if it never does.
   */
  function scrollTo(id: string) {
    const el = document.getElementById(id);
    if (el) el.scrollIntoView?.({ block: "start", behavior: reduced ? "auto" : "smooth" });
    else window.location.hash = id;
  }

  const chip = (question: AskQuestionDto) => (
    <Chip
      key={question.id}
      label={
        question.locked ? (
          <>
            {question.text}
            <Box component="span" sx={visuallyHidden}>
              {LOCKED_SUFFIX}
            </Box>
          </>
        ) : (
          question.text
        )
      }
      clickable
      component="button"
      color={asked?.id === question.id ? "primary" : "default"}
      variant={asked?.id === question.id ? "filled" : "outlined"}
      aria-pressed={asked?.id === question.id}
      icon={question.locked ? <LockOutlinedIcon fontSize="small" aria-hidden /> : undefined}
      onClick={() => press(question.id)}
      ref={(el: HTMLElement | null) => {
        if (el) chips.current.set(question.id, el);
        else chips.current.delete(question.id);
      }}
      sx={CHIP_SX}
    />
  );

  const groups: Array<{ group: string; heading: string; questions: AskQuestionDto[] }> = [];
  for (const question of questions) {
    const g = groups.find((x) => x.group === question.group);
    if (g) g.questions.push(question);
    else groups.push({ group: question.group, heading: question.groupHeading, questions: [question] });
  }

  // A step with nowhere to go is not drawn: no fallback address, no empty proposal link.
  function step(s: AskStepDto) {
    const k = `${s.kind}-${s.label}`;
    switch (s.kind) {
      case "APPROVE_ALL": {
        if (s.proposalIds.length === 0) return null;
        if (locked) return <PaidButton key={k} label={s.label} variant="outlined" size="small" />;
        const reading = approveAll.phase === "loading";
        return (
          <Button
            key={k}
            variant="outlined"
            size="small"
            sx={TOUCH}
            disabled={approveAll.phase !== "idle"}
            aria-busy={reading}
            onClick={(e) => void approveAll.openWith(s.proposalIds, e.currentTarget)}
          >
            {s.label}
          </Button>
        );
      }
      case "UPGRADE":
        return (
          <Button key={k} variant="outlined" size="small" sx={TOUCH} onClick={openPlan}>
            {s.label}
          </Button>
        );
      case "CONSOLE":
        if (s.href === null || !s.href.startsWith(CONSOLE_ORIGIN)) return null;
        return (
          // Named in full by aria-label: a hidden span's leading space is lost by some name computations ("console(opens…").
          <Button key={k} size="small" sx={TOUCH} href={s.href} target="_blank" rel="noopener noreferrer" aria-label={`${s.label}${NEW_TAB}`}>
            {s.label}
          </Button>
        );
      case "PROPOSAL":
        if (s.proposalIds.length === 0) return null;
        return (
          <Button key={k} size="small" sx={TOUCH} component={RouterLink} to={`/p/${encodeURIComponent(s.proposalIds[0])}`}>
            {s.label}
          </Button>
        );
      default: {
        const href = s.href;
        if (!internal(href)) return null;
        // Home's own sections are on this page: brought into view, no navigation.
        if (href.startsWith("/home#")) {
          return (
            <Button key={k} size="small" sx={TOUCH} onClick={() => scrollTo(href.slice("/home#".length))}>
              {s.label}
            </Button>
          );
        }
        return (
          <Button key={k} size="small" sx={TOUCH} component={RouterLink} to={href}>
            {s.label}
          </Button>
        );
      }
    }
  }

  function body(a: AskAnswerDto) {
    const labels = [...new Set(a.figures.map((f) => f.label))];
    return (
      <>
        {a.state !== "ANSWERED" && (
          <Stack direction="row" spacing={0.75} sx={{ mt: 1, alignItems: "center", color: "text.secondary" }}>
            <InfoOutlinedIcon fontSize="small" aria-hidden />
            <Typography component="span" variant="body2" sx={{ fontWeight: 600, color: "inherit" }}>
              {STATE_LABEL[a.state]}
            </Typography>
          </Stack>
        )}
        <Typography component="p" sx={{ mt: 1, maxWidth: "75ch" }}>
          {a.sentence}
        </Typography>
        {labels.length > 0 && (
          <Stack direction="row" spacing={0.75} useFlexGap sx={{ mt: 0.75, flexWrap: "wrap" }}>
            {labels.map((l) => (
              <Chip key={l} size="small" variant="outlined" label={l} />
            ))}
          </Stack>
        )}
        {a.notes.map((n) => (
          <Typography key={n} component="p" variant="body2" sx={{ mt: 0.75, maxWidth: "75ch" }}>
            {n}
          </Typography>
        ))}
        {a.items.length > 0 && (
          <Box sx={{ mt: 1.5 }}>
            {a.itemsHeading && (
              <Typography component="p" variant="body2" sx={{ fontWeight: 600 }}>
                {a.itemsHeading}
              </Typography>
            )}
            <Box component="ul" sx={{ m: 0, mt: 0.5, pl: 2.5 }}>
              {a.items.map((it, i) => (
                <Typography key={`${it.label}-${i}`} component="li" variant="body2" sx={{ mb: 0.75, overflowWrap: "anywhere" }}>
                  {internal(it.href) ? (
                    <Link component={RouterLink} to={it.href}>
                      {it.label}
                    </Link>
                  ) : (
                    <Box component="span" sx={{ fontWeight: 500 }}>
                      {it.label}
                    </Box>
                  )}
                  {it.detail && (
                    <Box component="span" sx={{ color: "text.secondary" }}>
                      {` · ${it.detail}`}
                    </Box>
                  )}
                  {it.proposalId && it.proposalLabel && (
                    <>
                      {" "}
                      <Link component={RouterLink} to={`/p/${encodeURIComponent(it.proposalId)}`}>
                        {it.proposalLabel}
                      </Link>
                    </>
                  )}
                </Typography>
              ))}
            </Box>
            {a.moreCount > 0 && (
              <Typography component="p" variant="body2">
                {andMore(a.moreCount)}
                {internal(a.listHref) && a.listLabel && (
                  <>
                    {" · "}
                    <Link component={RouterLink} to={a.listHref}>
                      {a.listLabel}
                    </Link>
                  </>
                )}
              </Typography>
            )}
          </Box>
        )}
        {a.next.length > 0 && (
          <Stack direction="row" spacing={1} useFlexGap sx={{ mt: 1.5, flexWrap: "wrap" }}>
            {a.next.map(step)}
          </Stack>
        )}
        {a.figures.length > 0 && (
          <Box component="details" sx={{ mt: 1.5 }}>
            <Box component="summary" sx={{ ...TOUCH, cursor: "pointer", typography: "body2", display: "list-item" }}>
              {HOW_COUNTED}
            </Box>
            <Box component="ul" sx={{ m: 0, mt: 0.5, pl: 2.5 }}>
              {a.figures.map((f) => (
                <Typography key={f.line} component="li" variant="body2">
                  {f.line}
                </Typography>
              ))}
            </Box>
          </Box>
        )}
        <Typography component="p" variant="caption" sx={{ display: "block", mt: 1.5, color: "text.secondary" }}>
          {a.footer}
        </Typography>
        {a.related.length > 0 && (
          <Box sx={{ mt: 1.5 }}>
            <Typography component="h4" variant="body2" sx={{ fontWeight: 600, mb: 0.5 }}>
              {ASK_NEXT}
            </Typography>
            <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap" }}>
              {a.related.map((r) => (
                <Chip key={r.id} label={r.text} clickable component="button" variant="outlined" onClick={() => press(r.id)} sx={CHIP_SX} />
              ))}
            </Stack>
          </Box>
        )}
      </>
    );
  }

  return (
    <Box component="section" aria-labelledby={headingId} sx={{ mb: 3 }}>
      {/* One row: the heading, and the toggle where the eye lands after it (not under the chips), so collapsed is two rows. */}
      {/* Never wraps: a long agent name wraps inside the heading, and the toggle stays on the right, on the heading's row. */}
      <Stack direction="row" sx={{ alignItems: "center", justifyContent: "space-between", gap: 1, mb: 1 }}>
        <Typography id={headingId} variant="h3" component="h2" sx={{ minWidth: 0, overflowWrap: "anywhere" }}>
          {askHeading(agentName)}
        </Typography>
        <Button
          ref={toggleRef}
          size="small"
          aria-expanded={expanded}
          aria-controls={chipsId}
          onClick={toggle}
          endIcon={expanded ? <ExpandLessIcon aria-hidden /> : <ExpandMoreIcon aria-hidden />}
          sx={{ ...TOUCH, mr: -1, flexShrink: 0, whiteSpace: "nowrap" }}
        >
          {expanded ? FEWER_QUESTIONS : allQuestions(questions.length)}
        </Button>
      </Stack>
      {expanded ? (
        <Box id={chipsId}>
          {/* The intro is for whoever opens the whole list; collapsed, the strip stays a strip. */}
          <Typography component="p" variant="body2" sx={{ color: "text.secondary", mt: -0.5, mb: 1.5 }}>
            {ASK_INTRO}
          </Typography>
          {groups.map((g) => (
            <Box key={g.group} sx={{ mb: 1.5 }}>
              <Typography variant="subtitle2" component="h3" sx={{ mb: 0.75 }}>
                {g.heading}
              </Typography>
              <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap" }}>
                {g.questions.map(chip)}
              </Stack>
            </Box>
          ))}
        </Box>
      ) : (
        <Stack id={chipsId} direction="row" spacing={1} useFlexGap sx={{ flexWrap: "wrap" }}>
          {questions.filter((x) => x.starred).map(chip)}
        </Stack>
      )}
      <Box role="status" aria-live="polite" sx={visuallyHidden}>
        {live}
      </Box>
      {asked && view?.kind === "loading" && (
        <Skeleton variant="rounded" height={140} aria-busy="true" aria-label={LOADING_LABEL} sx={{ mt: 2 }} />
      )}
      {asked && view && view.kind !== "loading" && (
        <Card
          id={cardId}
          variant="outlined"
          component="section"
          role="region"
          aria-labelledby={answerId}
          onKeyDown={(e) => {
            if (e.key === "Escape") {
              e.stopPropagation();
              close();
            }
          }}
          sx={{ mt: 2, p: { xs: 2, md: 2.5 } }}
        >
          <Stack direction="row" sx={{ justifyContent: "space-between", alignItems: "flex-start", gap: 1 }}>
            <Typography id={answerId} tabIndex={-1} variant="h5" component="h3" sx={{ outline: "none" }}>
              {asked.text}
            </Typography>
            <Button size="small" onClick={close} aria-label={CLOSE_LABEL} sx={TOUCH}>
              {CLOSE}
            </Button>
          </Stack>
          {/* Not an error (spec §2.2): a newer scan is news, said as the state lines are, with the way to it. */}
          {view.kind === "stale" && (
            <Stack direction="row" spacing={0.75} useFlexGap sx={{ mt: 1, alignItems: "center", flexWrap: "wrap", color: "text.secondary" }}>
              <InfoOutlinedIcon fontSize="small" aria-hidden />
              <Typography component="p" variant="body2" sx={{ color: "text.primary" }}>
                {STALE_ANSWER}
              </Typography>
              <Button size="small" sx={TOUCH} onClick={() => window.location.reload()}>
                {RELOAD}
              </Button>
            </Stack>
          )}
          {/* role none: the live region above already says it once. */}
          {view.kind === "error" && (
            <Alert
              role="none"
              severity="warning"
              variant="outlined"
              sx={{ mt: 1 }}
              action={
                <Button color="inherit" size="small" onClick={() => setAttempt((n) => n + 1)}>
                  {TRY_AGAIN}
                </Button>
              }
            >
              {askFailure(agentName)}
            </Alert>
          )}
          {view.kind === "ok" && body(view.answer)}
        </Card>
      )}
      {approveAll.notices}
    </Box>
  );
}

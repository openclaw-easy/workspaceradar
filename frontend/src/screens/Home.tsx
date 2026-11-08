/**
 * Home (agent spec §5.2). While the agent is off it is the dashboard, unchanged. While it is on,
 * the page is headed with the agent's name and opens with what the agent found and proposes
 * (`AgentPanel`), above the savings figure it speaks from; the action brief card goes, since the
 * agent's lead says the same thing in the briefing's words.
 *
 * `?proposal=<id>` (from `/p/:id`, an email's link) is handed to the panel, which brings that
 * card into view.
 */
import { useState } from "react";
import { useSearchParams } from "react-router";
import type { PlanType, RoutineDto, SessionDto } from "../api/types";
import AgentPanel from "./AgentPanel";
import { useProfileCard } from "./useProfileCard";
import UpgradeNotice from "./UpgradeNotice";
import Dashboard, { type DashboardProps } from "./Dashboard";

export interface HomeProps extends DashboardProps {
  session: SessionDto;
  /** A plan saved from the profile card replaces the session, as Settings does. */
  onSessionChange?: (session: SessionDto) => void;
  /** Asks for the scan to be priced again after the plan changed. */
  onRepriced?: () => void;
}

export default function Home({ session, onSessionChange, onRepriced, ...dashboard }: HomeProps) {
  const [searchParams] = useSearchParams();
  // Both live here, in a parent the dashboard's branches cannot unmount: a plan save reprices the
  // scan, and the card must still be open, saying "Saved.", when the figure is back.
  const [routines, setRoutines] = useState<RoutineDto[]>([]);
  const profileCard = useProfileCard({
    enabled: session.agentEnabled,
    planType: session.planType,
    renewalDate: session.renewalDate,
    onPlanSaved: (planType: PlanType, renewalDate: string | null) => {
      onSessionChange?.({ ...session, planType, renewalDate });
      onRepriced?.();
    },
  });
  if (!session.agentEnabled) return <Dashboard {...dashboard} />;

  const openProposalId = searchParams.get("proposal");
  return (
    <Dashboard
      {...dashboard}
      heading={session.agentName ?? "Your agent"}
      overline={session.agentName ? "Your agent" : "Home"}
      showBrief={false}
      belowNumber={
        <>
          <UpgradeNotice tenantId={session.tenantId} routines={routines} />
          {profileCard}
        </>
      }
      agent={({ jobId, status }) => (
        <AgentPanel
          jobId={jobId}
          status={status}
          openProposalId={openProposalId}
          planType={session.planType}
          renewalDate={session.renewalDate}
          onRoutines={setRoutines}
        />
      )}
    />
  );
}

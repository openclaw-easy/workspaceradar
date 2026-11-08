/** "Your domain as I see it": the card on its own, keeping its state while it stays mounted. Home uses `useProfileCard` instead. */
import { type ProfileCardProps, useProfileCard } from "./useProfileCard";

export type { ProfileCardProps };

export default function ProfileCard(props: ProfileCardProps) {
  return useProfileCard(props);
}

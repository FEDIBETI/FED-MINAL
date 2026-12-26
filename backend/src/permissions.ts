export type StaffRole = "creator" | "admin" | "moderator" | "user";
export type StaffCapability =
  | "dashboard.read"
  | "users.read"
  | "audit.read"
  | "reports.read"
  | "reports.review"
  | "users.moderate"
  | "appeals.review"
  | "staff.manage"
  | "network.manage"
  | "security.manage";

const ROLE_CAPABILITIES: Record<StaffRole, readonly StaffCapability[]> = {
  creator: [
    "dashboard.read", "users.read", "audit.read", "reports.read",
    "reports.review", "users.moderate", "appeals.review", "staff.manage", "network.manage", "security.manage"
  ],
  admin: [
    "dashboard.read", "users.read", "audit.read", "reports.read",
    "reports.review", "users.moderate"
  ],
  moderator: ["reports.read", "reports.review"],
  user: []
};

export function canAccessStaffCapability(role: string, capability: StaffCapability): boolean {
  if (!Object.prototype.hasOwnProperty.call(ROLE_CAPABILITIES, role)) return false;
  return ROLE_CAPABILITIES[role as StaffRole].includes(capability);
}

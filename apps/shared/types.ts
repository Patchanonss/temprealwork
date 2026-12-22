export interface Merchant {
  merchantId: string;
  legalName: string;
  country: string;
  status: string;
  createdAt: string;
}

export interface MerchantReview {
  id: string;
  action: string;
  fromStatus: string;
  toStatus: string;
  actor: string;
  reason: string | null;
  createdAt: string;
}

export interface Payment {
  id: string;
  merchantId: string;
  currency: string;
  amountMinor: number;
  authorizedMinor: number;
  capturedMinor: number;
  reversedMinor?: number;
  status: string;
  scenario: string;
  expiresAt?: string | null;
  scaChallengeId?: string | null;
  scaStatus?: string | null;
  createdAt?: string;
}

export interface PaymentPage {
  items: Payment[];
  nextCursor: string | null;
}

export interface ProviderAssignment {
  provider: string;
  routeRevision: number | null;
  failoverFrom?: string | null;
}

export interface JournalPosting {
  account: string;
  side: string;
  amountMinor: number;
}

export interface JournalEntry {
  id: string;
  paymentId?: string;
  movementId?: string;
  entryType?: string;
  currency: string;
  occurredAt?: string;
  createdAt?: string;
  postings: JournalPosting[];
}

export interface Balance {
  currency: string;
  pendingMinor: number;
  availableMinor: number;
  reservedMinor: number;
  outstandingDisputeDebtMinor: number;
}

export interface ExtendedBalance {
  currency: string;
  pendingMinor: number;
  availableMinor: number;
  reservedMinor: number;
  rollingReserveMinor: number;
  manualHoldMinor: number;
  netAvailableMinor: number;
}

export interface Movement {
  id: string;
  type: string;
  status: string;
  currency: string;
  amountMinor: number;
  feeMinor: number;
  paymentId: string | null;
  beneficiaryId: string | null;
  createdAt: string;
}

export interface SettlementItem {
  id: string;
  paymentId: string;
  amountMinor: number;
  feeMinor: number;
  currency: string;
}

export interface ReserveEntry {
  id: string;
  currency: string;
  amountMinor: number;
  status: string;
  releaseAt: string;
  createdAt: string;
}

export interface ManualHold {
  id: string;
  currency: string;
  amountMinor: number;
  reason: string;
  status: string;
  createdAt: string;
  releasedAt: string | null;
}

export interface FeeSchedule {
  merchantId: string;
  currency: string;
  percentageBps: number;
  fixedMinor: number;
  updatedAt?: string;
}

export interface ReservePolicy {
  merchantId: string;
  currency: string;
  percentageBps: number;
  holdDays: number;
}

export interface SettlementSchedule {
  merchantId: string;
  currency: string;
  cadence: string;
  delayDays: number;
  active: boolean;
}

export interface SettlementBatch {
  id: string;
  currency: string;
  totalMinor: number;
  feeMinor: number;
  status: string;
  createdAt: string;
}

export interface PayoutPolicy {
  merchantId: string;
  currency: string;
  autoApproveMaxMinor: number;
  fourEyesThresholdMinor: number;
}

export interface PayoutGovernanceItem {
  id: string;
  beneficiaryId: string;
  currency: string;
  amountMinor: number;
  status: string;
  approvalsRequired: number;
  approvalsReceived: number;
  createdAt: string;
}

export interface RefundAllocation {
  paymentId: string;
  capturedMinor: number;
  refundedMinor: number;
  remainingRefundableMinor: number;
  fromPendingMinor: number;
  fromAvailableMinor: number;
}

export interface Beneficiary {
  id: string;
  name: string;
  currency: string;
  bankReference: string;
}

export interface Activity {
  journalId: string;
  reference: string;
  type: string;
  amountMinor: number;
  feeMinor: number;
  occurredAt: string;
  paymentId: string | null;
}

export interface Statement {
  merchantId: string;
  currency: string;
  items: Activity[];
  totals: {
    type: string;
    count: number;
    amountMinor: number;
    feeMinor: number;
  }[];
  opening: {
    pendingMinor: number;
    availableMinor: number;
    disputeDebtMinor: number;
  };
  closing: {
    pendingMinor: number;
    availableMinor: number;
    disputeDebtMinor: number;
  };
  nextCursor: string | null;
}

export interface ExportJob {
  jobId: string;
  merchantId: string;
  currency: string;
  status: string;
  rowCount?: number;
  createdAt?: string;
  completedAt?: string | null;
  error?: string | null;
}

export interface ActivitySummary {
  merchantId: string;
  currency: string;
  totalEvents?: number;
  byType?: Record<string, { count: number; amountMinor: number }>;
  [key: string]: unknown;
}

export interface Dispute {
  id: string;
  paymentId: string;
  providerReference: string;
  currency: string;
  amountMinor: number;
  status: string;
  reason: string;
  deadline: string;
  chargedDebtMinor: number;
}

export interface DisputeEvidence {
  id: string;
  reference: string;
  description: string;
  createdAt: string;
}

export interface DisputeHistoryItem {
  id: string;
  action: string;
  fromStatus: string;
  toStatus: string;
  reason: string | null;
  createdAt: string;
}

export interface DisputeDeadlineItem {
  id: string;
  merchantId: string;
  paymentId: string;
  currency: string;
  amountMinor: number;
  status: string;
  deadline: string;
  overdue?: boolean;
}

export interface RiskPolicy {
  merchantId: string;
  currency: string;
  maxAmountMinor: number;
  reviewAmountMinor: number;
  velocityLimit: number;
  windowSeconds: number;
}

export interface RiskRule {
  id: string;
  name: string;
  dimension: string;
  operator: string;
  threshold: string;
  action: string;
  priority: number;
  active: boolean;
}

export interface RiskAssessment {
  id: string;
  paymentId: string;
  amountMinor: number;
  currency: string;
  status: string;
  reason: string;
  observedVelocity: number;
  assessedAt: string;
  assignee?: string | null;
  escalated?: boolean;
}

export interface RiskExplanation {
  assessmentId: string;
  decision: string;
  reason: string;
  rulesEvaluated?: { ruleName: string; matched: boolean; action: string }[];
  [key: string]: unknown;
}

export interface Dashboard {
  merchantId: string;
  currency: string;
  balance: Balance;
  counts: {
    riskReviews: number;
    openDisputes: number;
    overdueDisputes: number;
    reconciliationExceptions: number;
    pendingMovements: number;
  };
}

export interface Subscription {
  id: string;
  name: string;
  url: string;
  eventTypes: string[];
  active: boolean;
  signingSecret?: string;
}

export interface Delivery {
  id: string;
  eventId: string;
  eventType: string;
  status: string;
  attemptCount: number;
  lastStatusCode: number | null;
  lastError: string | null;
  createdAt: string;
}

export interface DeliveryAttempt {
  attemptNumber: number;
  startedAt: string;
  finishedAt: string | null;
  outcome: string;
  statusCode: number | null;
  error: string | null;
}

export interface ReconciliationRun {
  id: string;
  providerReference: string;
  currency: string;
  status: string;
  expectedCount: number;
  lineCount: number;
  exceptionCount: number;
  unresolvedCount: number;
}

export interface ReconciliationLine {
  id: string;
  activityType: string;
  reference: string;
  amountMinor: number;
  feeMinor: number;
  matched: boolean;
}

export interface ReconciliationException {
  id: string;
  type: string;
  activityType: string;
  reference: string;
  status: string;
  expectedMinor: number | null;
  actualMinor: number | null;
  reason: string | null;
}

export interface ReconciliationAdjustment {
  id: string;
  currency: string;
  amountMinor: number;
  direction: string;
  reason: string;
  status: string;
  requestedBy: string;
  approvedBy: string | null;
  createdAt: string;
}

export interface ProviderRoute {
  merchantId: string;
  currency: string;
  provider: string;
  revision: number;
  updatedAt: string;
}

export interface ProviderRoutingRule {
  id: string;
  currency: string;
  minAmountMinor: number;
  maxAmountMinor: number;
  primaryProvider: string;
  failoverProvider: string | null;
  priority: number;
}

export interface KycRule {
  country: string;
  requiredDocuments: string[];
  updatedAt?: string;
}

export interface KycStatus {
  merchantId: string;
  country: string;
  status: string;
  requiredDocuments: string[];
  missingDocuments: string[];
  verifiedDocuments: string[];
}

export interface KycDocument {
  id: string;
  documentType: string;
  reference: string;
  status: string;
  reason?: string | null;
  submittedAt?: string;
  reviewedAt?: string | null;
}

export interface ApiKey {
  id: string;
  name: string;
  role: string;
  createdAt: string;
  revokedAt: string | null;
  token?: string;
}

export interface Member {
  id: string;
  email: string;
  displayName: string;
  role: string;
  status: string;
}

export interface ActiveSession {
  id: string;
  memberId: string;
  email?: string;
  role?: string;
  createdAt: string;
  expiresAt: string;
}

export interface Operator {
  id: string;
  email: string;
  displayName: string;
  role: string;
  active: boolean;
  createdAt?: string;
}

export interface ApprovalRequest {
  id: string;
  action: string;
  targetType: string;
  targetId: string;
  status: string;
  requestedBy: string;
  decidedBy?: string | null;
  reason?: string | null;
  createdAt: string;
}

export interface OperationalHealth {
  status: string;
  database?: string;
  migrations?: { applied: number; latest?: string };
  queues?: Record<string, number>;
  [key: string]: unknown;
}

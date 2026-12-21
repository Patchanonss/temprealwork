export interface Merchant {
  merchantId: string;
  legalName: string;
  country: string;
  status: string;
  createdAt: string;
}
export interface Payment {
  id: string;
  merchantId: string;
  currency: string;
  amountMinor: number;
  authorizedMinor: number;
  capturedMinor: number;
  status: string;
  scenario: string;
}
export interface Balance {
  currency: string;
  pendingMinor: number;
  availableMinor: number;
  reservedMinor: number;
  outstandingDisputeDebtMinor: number;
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
export interface RiskAssessment {
  id: string;
  paymentId: string;
  amountMinor: number;
  currency: string;
  status: string;
  reason: string;
  observedVelocity: number;
  assessedAt: string;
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

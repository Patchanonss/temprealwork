import { useState, type FormEvent } from "react";
import {
  date,
  merchantPath,
  minor,
  money,
  short,
  useCommands,
  useResource,
} from "../../../../shared/api";
import { Link, useDocumentTitle } from "../../../../shared/router";
import {
  Feedback,
  Field,
  Form,
  Metric,
  ModalDialog,
  PageHeading,
  Panel,
  Status,
  Table,
} from "../../../../shared/ui";
import type {
  Balance,
  Beneficiary,
  JournalEntry,
  ManualHold,
  Movement,
  ReserveEntry,
  SettlementItem,
} from "../../../../shared/types";
import type { MerchantCredentials } from "../auth/LoginPage";

export function FundsPage({
  credentials,
  currency,
}: {
  credentials: MerchantCredentials;
  currency: string;
}) {
  useDocumentTitle("Money movement | Merchant Portal · Meridian Pay");
  const base = merchantPath(credentials.merchantId);
  const balance = useResource<Balance>(
    base + "/balances/" + currency,
    credentials,
  );
  const beneficiaries = useResource<Beneficiary[]>(
    base + "/beneficiaries",
    credentials,
  );
  const payouts = useResource<Movement[]>(base + "/payouts", credentials);
  const settlements = useResource<Movement[]>(
    base + "/settlements",
    credentials,
  );
  const reserves = useResource<ReserveEntry[]>(base + "/reserves", credentials);
  const holds = useResource<ManualHold[]>(base + "/holds", credentials);

  const [selectedSettlementId, setSelectedSettlementId] = useState("");
  const settlementItems = useResource<SettlementItem[]>(
    selectedSettlementId
      ? base + "/settlements/" + selectedSettlementId + "/items"
      : null,
    credentials,
  );

  const [journalMovementId, setJournalMovementId] = useState("");
  const movementJournal = useResource<JournalEntry[]>(
    journalMovementId
      ? base + "/movements/" + journalMovementId + "/journal"
      : null,
    credentials,
  );

  const [name, setName] = useState("");
  const [reference, setReference] = useState("");
  const [beneficiary, setBeneficiary] = useState("");
  const [amount, setAmount] = useState("");
  const [validation, setValidation] = useState("");
  const commands = useCommands(credentials);

  function reloadAll() {
    balance.reload();
    payouts.reload();
    settlements.reload();
    beneficiaries.reload();
    reserves.reload();
    holds.reload();
  }

  async function addBeneficiary(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const b = await commands.execute<Beneficiary>(
      base + "/beneficiaries",
      { name, bankReference: reference, currency },
      "POST",
      true,
    );
    if (b) {
      setBeneficiary(b.id);
      beneficiaries.reload();
      setName("");
      setReference("");
    }
  }

  async function requestPayout(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    setValidation("");
    try {
      const p = await commands.execute(
        base + "/payouts",
        { beneficiaryId: beneficiary, amountMinor: minor(amount) },
        "POST",
        true,
      );
      if (p) {
        payouts.reload();
        balance.reload();
        setAmount("");
      }
    } catch (e) {
      setValidation((e as Error).message);
    }
  }

  return (
    <>
      <PageHeading
        title="Money movement"
        description="Manage beneficiaries, request payouts, inspect settlement items, journals, reserves, and holds."
        action={
          <button
            type="button"
            className="secondary compact"
            onClick={reloadAll}
          >
            Refresh
          </button>
        }
      />
      <div className="grid metrics">
        <Metric
          label="Available"
          value={money(balance.data?.availableMinor, currency)}
        />
        <Metric
          label="Pending"
          value={money(balance.data?.pendingMinor, currency)}
        />
        <Metric
          label="Reserved"
          value={money(balance.data?.reservedMinor, currency)}
        />
        <Metric
          label="Dispute debt"
          value={money(balance.data?.outstandingDisputeDebtMinor, currency)}
        />
      </div>
      <Feedback
        error={validation || commands.error || balance.error}
        message={commands.message}
      />
      <div className="grid two">
        <Panel title="New beneficiary">
          <Form
            submit="Add beneficiary"
            onSubmit={addBeneficiary}
            busy={commands.busy}
          >
            <Field label="Name">
              <input
                required
                value={name}
                onChange={(e) => setName(e.target.value)}
              />
            </Field>
            <Field label="Simulated bank reference">
              <input
                required
                value={reference}
                onChange={(e) => setReference(e.target.value)}
              />
            </Field>
            <p className="muted">Currency: {currency}</p>
          </Form>
        </Panel>
        <Panel title="Request payout">
          <Form
            submit="Request payout"
            onSubmit={requestPayout}
            busy={commands.busy}
          >
            <Field label="Beneficiary">
              <select
                required
                value={beneficiary}
                onChange={(e) => setBeneficiary(e.target.value)}
              >
                <option value="">Select beneficiary</option>
                {beneficiaries.data
                  ?.filter((b) => b.currency === currency)
                  .map((b) => (
                    <option key={b.id} value={b.id}>
                      {b.name} · {b.currency}
                    </option>
                  ))}
              </select>
            </Field>
            <Field label="Amount (minor units)">
              <input
                required
                min="1"
                type="number"
                value={amount}
                onChange={(e) => setAmount(e.target.value)}
              />
            </Field>
            <p className="muted">
              Operations must approve and execute the request. Funds are
              reserved immediately.
            </p>
          </Form>
        </Panel>
      </div>
      <div className="stack">
        <Panel title="Payout history">
          <Feedback error={payouts.error} />
          <Table
            caption="Payout history"
            rows={payouts.data ?? []}
            rowKey={(r) => r.id}
            columns={[
              {
                label: "Reference",
                render: (r) => (
                  <span className="id-text" title={r.id}>
                    {short(r.id)}
                  </span>
                ),
              },
              {
                label: "Amount",
                render: (r) => money(r.amountMinor, r.currency),
              },
              { label: "Status", render: (r) => <Status value={r.status} /> },
              { label: "Created", render: (r) => date(r.createdAt) },
              {
                label: "Journal",
                render: (r) => (
                  <button
                    type="button"
                    className="secondary compact"
                    onClick={() => setJournalMovementId(r.id)}
                  >
                    Journal
                  </button>
                ),
              },
            ]}
          />
        </Panel>
        <Panel
          title="Settlements"
          subtitle="Select a settlement to inspect its line items."
        >
          <Feedback error={settlements.error} />
          <Table
            caption="Merchant settlements"
            rows={settlements.data ?? []}
            rowKey={(r) => r.id}
            onSelect={(r) => setSelectedSettlementId(r.id)}
            columns={[
              {
                label: "Settlement",
                render: (r) => (
                  <span className="id-text" title={r.id}>
                    {short(r.id)}
                  </span>
                ),
              },
              {
                label: "Amount",
                render: (r) => money(r.amountMinor, r.currency),
              },
              { label: "Fee", render: (r) => money(r.feeMinor, r.currency) },
              { label: "Status", render: (r) => <Status value={r.status} /> },
              { label: "Created", render: (r) => date(r.createdAt) },
              {
                label: "Actions",
                render: (r) => (
                  <div className="button-row">
                    <button
                      type="button"
                      className="secondary compact"
                      onClick={(e) => {
                        e.stopPropagation();
                        setSelectedSettlementId(r.id);
                      }}
                    >
                      Items
                    </button>
                    <button
                      type="button"
                      className="secondary compact"
                      onClick={(e) => {
                        e.stopPropagation();
                        setJournalMovementId(r.id);
                      }}
                    >
                      Journal
                    </button>
                  </div>
                ),
              },
            ]}
          />
        </Panel>
        <div className="grid two">
          <Panel title="Rolling reserves">
            <Feedback error={reserves.error} loading={reserves.loading} />
            <Table
              caption="Rolling reserves"
              rows={reserves.data ?? []}
              rowKey={(r) => r.id}
              columns={[
                { label: "ID", render: (r) => short(r.id) },
                {
                  label: "Amount",
                  render: (r) => money(r.amountMinor, r.currency),
                },
                { label: "Status", render: (r) => <Status value={r.status} /> },
                { label: "Release at", render: (r) => date(r.releaseAt) },
              ]}
            />
          </Panel>
          <Panel title="Manual holds">
            <Feedback error={holds.error} loading={holds.loading} />
            <Table
              caption="Manual holds"
              rows={holds.data ?? []}
              rowKey={(h) => h.id}
              columns={[
                { label: "Reason", render: (h) => h.reason },
                {
                  label: "Amount",
                  render: (h) => money(h.amountMinor, h.currency),
                },
                { label: "Status", render: (h) => <Status value={h.status} /> },
                { label: "Created", render: (h) => date(h.createdAt) },
              ]}
            />
          </Panel>
        </div>
      </div>
      <ModalDialog
        open={Boolean(selectedSettlementId)}
        title={`Settlement items · ${short(selectedSettlementId)}`}
        onClose={() => setSelectedSettlementId("")}
      >
        <Feedback
          error={settlementItems.error}
          loading={settlementItems.loading}
        />
        <Table
          caption="Settlement items"
          rows={settlementItems.data ?? []}
          rowKey={(i) => i.id}
          columns={[
            {
              label: "Payment",
              render: (i) => (
                <Link
                  to={`/payments/${encodeURIComponent(i.paymentId)}`}
                  className="inline-link id-text"
                  onClick={() => setSelectedSettlementId("")}
                >
                  {short(i.paymentId)}
                </Link>
              ),
            },
            {
              label: "Amount",
              render: (i) => money(i.amountMinor, i.currency),
            },
            { label: "Fee", render: (i) => money(i.feeMinor, i.currency) },
          ]}
        />
      </ModalDialog>
      <ModalDialog
        open={Boolean(journalMovementId)}
        title={`Movement journal · ${short(journalMovementId)}`}
        onClose={() => setJournalMovementId("")}
      >
        <Feedback
          error={movementJournal.error}
          loading={movementJournal.loading}
        />
        <Table
          caption="Movement journal entries"
          rows={movementJournal.data ?? []}
          rowKey={(j) => j.id}
          columns={[
            {
              label: "Entry",
              render: (j) => <Status value={j.entryType ?? "POSTED"} />,
            },
            {
              label: "Postings",
              render: (j) =>
                (j.postings ?? [])
                  .map(
                    (p) =>
                      `${p.side} ${p.account} ${money(p.amountMinor, j.currency)}`,
                  )
                  .join(" · "),
            },
            {
              label: "Occurred",
              render: (j) => date(j.occurredAt ?? j.createdAt),
            },
          ]}
        />
      </ModalDialog>
    </>
  );
}

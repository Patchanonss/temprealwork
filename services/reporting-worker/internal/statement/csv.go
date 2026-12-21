package statement

import (
	"encoding/csv"
	"io"
	"strconv"
	"time"
)

func WriteCSV(w io.Writer, report Statement) error {
	writer := csv.NewWriter(w)
	if err := writer.Write([]string{"journal_id", "reference", "type", "payment_id", "currency", "amount_minor", "fee_minor", "occurred_at"}); err != nil {
		return err
	}
	for _, item := range report.Items {
		paymentID := ""
		if item.PaymentID != nil {
			paymentID = *item.PaymentID
		}
		if err := writer.Write([]string{item.JournalID, item.Reference, item.Type, paymentID, report.Currency,
			strconv.FormatInt(item.AmountMinor, 10), strconv.FormatInt(item.FeeMinor, 10), item.OccurredAt.UTC().Format(time.RFC3339Nano)}); err != nil {
			return err
		}
	}
	writer.Flush()
	return writer.Error()
}

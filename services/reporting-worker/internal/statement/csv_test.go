package statement

import (
	"bytes"
	"encoding/csv"
	"strings"
	"testing"
	"time"
)

func TestCSVPreservesExactAmountsAndEscaping(t *testing.T) {
	payment := "payment"
	report := Statement{Currency: "USD", Items: []Item{{JournalID: "journal", Reference: "ref,quoted", Type: "CAPTURE", PaymentID: &payment, AmountMinor: 9223372036854775807, FeeMinor: 17, OccurredAt: time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC)}}}
	var output bytes.Buffer
	if err := WriteCSV(&output, report); err != nil {
		t.Fatal(err)
	}
	rows, err := csv.NewReader(strings.NewReader(output.String())).ReadAll()
	if err != nil {
		t.Fatal(err)
	}
	if len(rows) != 2 || rows[1][1] != "ref,quoted" || rows[1][5] != "9223372036854775807" || rows[1][6] != "17" || rows[1][7] != "2026-01-02T03:04:05Z" {
		t.Fatalf("rows: %#v", rows)
	}
}

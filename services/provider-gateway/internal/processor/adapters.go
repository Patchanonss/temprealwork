package processor

const (
	CardSimulator   = "CARD_SIMULATOR"
	BankSimulator   = "BANK_SIMULATOR"
	WalletSimulator = "WALLET_SIMULATOR"
)

type adapter interface {
	Supports(currency string) bool
}

type cardAdapter struct{}

func (cardAdapter) Supports(currency string) bool { return currencyPattern.MatchString(currency) }

type bankAdapter struct{}

func (bankAdapter) Supports(currency string) bool {
	switch currency {
	case "USD", "EUR", "GBP", "THB", "SGD", "JPY":
		return true
	default:
		return false
	}
}

type walletAdapter struct{}

func (walletAdapter) Supports(currency string) bool {
	switch currency {
	case "USD", "EUR", "GBP", "THB", "SGD", "JPY", "AUD", "CAD":
		return true
	default:
		return false
	}
}

func resolveAdapter(name string) (adapter, error) {
	switch name {
	case CardSimulator:
		return cardAdapter{}, nil
	case BankSimulator:
		return bankAdapter{}, nil
	case WalletSimulator:
		return walletAdapter{}, nil
	default:
		return nil, ErrInvalid
	}
}

func paymentProvider(name string) string {
	if name == "" {
		return CardSimulator
	}
	return name
}

func transferProvider(name, kind string) string {
	if name != "" {
		return name
	}
	if kind == "PAYOUT" {
		return BankSimulator
	}
	return CardSimulator
}

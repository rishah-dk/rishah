package rishah

import (
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
)

func hmacLig(indhold []byte, hemmelighed, hexSignatur string) bool {
	m := hmac.New(sha256.New, []byte(hemmelighed))
	m.Write(indhold)
	ventet := hex.EncodeToString(m.Sum(nil))
	return hmac.Equal([]byte(ventet), []byte(hexSignatur))
}

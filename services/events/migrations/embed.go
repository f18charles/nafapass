package migrations

import "embed"

// FS contains the ordered SQL migration files for the events schema.
//
//go:embed *.sql
var FS embed.FS

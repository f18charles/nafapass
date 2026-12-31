package migrations

import "embed"

// FS contains the ordered SQL migration files for the notifications schema.
//
//go:embed *.sql
var FS embed.FS

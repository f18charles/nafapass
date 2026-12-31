package templates

import (
	"bytes"
	"embed"
	"encoding/json"
	"fmt"
	htmltemplate "html/template"
	"text/template"

	"github.com/f18charles/nafapass/services/notifications/internal/domain"
)

//go:embed email/*.tmpl sms/*.tmpl
var FS embed.FS

type Renderer struct{}

func NewRenderer() *Renderer {
	return &Renderer{}
}

func (r *Renderer) Render(channel, name string, payload []byte) (subject string, body string, err error) {
	if !domain.ValidTemplate(channel, name) {
		return "", "", fmt.Errorf("unknown template %q for channel %q", name, channel)
	}
	data := map[string]any{}
	if len(payload) > 0 {
		if err := json.Unmarshal(payload, &data); err != nil {
			return "", "", fmt.Errorf("decode template payload: %w", err)
		}
	}
	var path string
	switch channel {
	case domain.ChannelEmail:
		path = "email/" + name + ".html.tmpl"
	case domain.ChannelSMS:
		path = "sms/" + name + ".txt.tmpl"
	default:
		return "", "", fmt.Errorf("unknown channel %q", channel)
	}
	raw, err := FS.ReadFile(path)
	if err != nil {
		return "", "", fmt.Errorf("read template %s: %w", path, err)
	}
	var buf bytes.Buffer
	if channel == domain.ChannelEmail {
		tmpl, parseErr := htmltemplate.New(name).Parse(string(raw))
		if parseErr != nil {
			return "", "", fmt.Errorf("parse template %s: %w", path, parseErr)
		}
		if execErr := tmpl.Execute(&buf, data); execErr != nil {
			return "", "", fmt.Errorf("render template %s: %w", path, execErr)
		}
	} else {
		tmpl, parseErr := template.New(name).Parse(string(raw))
		if parseErr != nil {
			return "", "", fmt.Errorf("parse template %s: %w", path, parseErr)
		}
		if execErr := tmpl.Execute(&buf, data); execErr != nil {
			return "", "", fmt.Errorf("render template %s: %w", path, execErr)
		}
	}
	return subjectFor(name), buf.String(), nil
}

func subjectFor(name string) string {
	switch name {
	case domain.TemplateGuestOTP:
		return "Your Nafapass code"
	case domain.TemplateEmailVerify:
		return "Verify your email"
	case domain.TemplatePasswordReset:
		return "Reset your password"
	case domain.TemplateTicketsIssued:
		return "Your tickets"
	case domain.TemplateEventUpdated:
		return "Event updated"
	case domain.TemplateEventCancelled:
		return "Event cancelled"
	case domain.TemplateRefundCompleted:
		return "Refund completed"
	default:
		return "Nafapass notification"
	}
}

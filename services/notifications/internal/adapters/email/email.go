package email

import (
	"context"
	"fmt"
	"sync"
)

type Message struct {
	To      string
	Subject string
	HTML    string
}

type Result struct {
	ProviderID   string
	Bounced      bool
	BounceReason string
}

type Error struct {
	Code      string
	Permanent bool
}

func (e *Error) Error() string {
	return e.Code
}

type Sender interface {
	Send(ctx context.Context, message Message) (Result, error)
}

type Behavior struct {
	TemporaryFailure bool
	PermanentFailure bool
	Bounce           bool
	BounceReason     string
	CrashAfterSend   bool
}

type Fake struct {
	mu       sync.Mutex
	Script   []Behavior
	Sent     []Message
	sequence int
}

func NewFake() *Fake {
	return &Fake{}
}

func (f *Fake) Enqueue(behavior Behavior) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.Script = append(f.Script, behavior)
}

func (f *Fake) SentMessages() []Message {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := make([]Message, len(f.Sent))
	copy(out, f.Sent)
	return out
}

func (f *Fake) Send(_ context.Context, message Message) (Result, error) {
	f.mu.Lock()
	behavior := Behavior{}
	if len(f.Script) > 0 {
		behavior = f.Script[0]
		f.Script = f.Script[1:]
	}
	f.Sent = append(f.Sent, message)
	f.sequence++
	seq := f.sequence
	f.mu.Unlock()

	if behavior.CrashAfterSend {
		return Result{}, &Error{Code: "fake.crash_after_send", Permanent: false}
	}
	if behavior.TemporaryFailure {
		return Result{}, &Error{Code: "fake.temporary_failure", Permanent: false}
	}
	if behavior.PermanentFailure {
		return Result{}, &Error{Code: "fake.permanent_failure", Permanent: true}
	}
	if behavior.Bounce {
		reason := behavior.BounceReason
		if reason == "" {
			reason = "mailbox_unavailable"
		}
		return Result{Bounced: true, BounceReason: reason}, nil
	}
	return Result{ProviderID: fmt.Sprintf("fake-email-%d", seq)}, nil
}

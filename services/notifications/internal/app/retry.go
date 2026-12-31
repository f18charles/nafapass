package app

import "time"

// Backoff returns base * 2^(attempts-1), capped at max.
func Backoff(attempts, baseMS, maxMS int) time.Duration {
	if baseMS <= 0 {
		baseMS = 1
	}
	if attempts < 1 {
		attempts = 1
	}
	if attempts > 30 {
		attempts = 30
	}
	multiplier := int64(1) << (attempts - 1)
	delayMS := int64(baseMS) * multiplier
	if maxMS > 0 && delayMS > int64(maxMS) {
		delayMS = int64(maxMS)
	}
	return time.Duration(delayMS) * time.Millisecond
}

package gateway

import (
	"context"
	"fmt"
	"sync"
	"time"

	"github.com/redis/go-redis/v9"
)

type RateLimitResult struct {
	Allowed       bool
	Limit         int
	Remaining     int
	RetryAfterSec int
}

type RateLimiter interface {
	Allow(ctx context.Context, key string) RateLimitResult
}

type windowCounter struct {
	bucket int64
	count  int
}

type MemoryRateLimiter struct {
	mu      sync.Mutex
	limit   int
	window  time.Duration
	now     func() time.Time
	buckets map[string]*windowCounter
}

func NewMemoryRateLimiter(limit int, window time.Duration) *MemoryRateLimiter {
	if limit <= 0 {
		limit = 600
	}
	if window <= 0 {
		window = time.Minute
	}
	return &MemoryRateLimiter{
		limit:   limit,
		window:  window,
		now:     time.Now,
		buckets: make(map[string]*windowCounter),
	}
}

func (m *MemoryRateLimiter) Allow(_ context.Context, key string) RateLimitResult {
	m.mu.Lock()
	defer m.mu.Unlock()
	now := m.now()
	winSec := int64(m.window.Seconds())
	if winSec <= 0 {
		winSec = 60
	}
	bucket := now.Unix() / winSec
	c, ok := m.buckets[key]
	if !ok || c.bucket != bucket {
		c = &windowCounter{bucket: bucket, count: 0}
		m.buckets[key] = c
	}
	if c.count >= m.limit {
		retryAfter := int((bucket+1)*winSec - now.Unix())
		if retryAfter < 1 {
			retryAfter = 1
		}
		return RateLimitResult{Allowed: false, Limit: m.limit, Remaining: 0, RetryAfterSec: retryAfter}
	}
	c.count++
	return RateLimitResult{Allowed: true, Limit: m.limit, Remaining: m.limit - c.count}
}

type RedisRateLimiter struct {
	client   *redis.Client
	fallback *MemoryRateLimiter
	limit    int
	window   time.Duration
}

func NewRedisRateLimiter(addr string, limit int, window time.Duration) *RedisRateLimiter {
	if limit <= 0 {
		limit = 600
	}
	if window <= 0 {
		window = time.Minute
	}
	client := redis.NewClient(&redis.Options{
		Addr:         addr,
		DialTimeout:  300 * time.Millisecond,
		ReadTimeout:  300 * time.Millisecond,
		WriteTimeout: 300 * time.Millisecond,
	})
	return &RedisRateLimiter{
		client:   client,
		fallback: NewMemoryRateLimiter(limit, window),
		limit:    limit,
		window:   window,
	}
}

func (r *RedisRateLimiter) Allow(ctx context.Context, key string) RateLimitResult {
	winSec := int64(r.window.Seconds())
	if winSec <= 0 {
		winSec = 60
	}
	now := time.Now()
	bucket := now.Unix() / winSec
	redisKey := fmt.Sprintf("meridian:ratelimit:%s:%d", key, bucket)

	cctx, cancel := context.WithTimeout(ctx, 250*time.Millisecond)
	defer cancel()
	pipe := r.client.Pipeline()
	incr := pipe.Incr(cctx, redisKey)
	pipe.Expire(cctx, redisKey, r.window+5*time.Second)
	if _, err := pipe.Exec(cctx); err != nil {
		// Resilient fallback if Redis is temporarily unreachable.
		return r.fallback.Allow(ctx, key)
	}
	count := int(incr.Val())
	if count > r.limit {
		retryAfter := int((bucket+1)*winSec - now.Unix())
		if retryAfter < 1 {
			retryAfter = 1
		}
		return RateLimitResult{Allowed: false, Limit: r.limit, Remaining: 0, RetryAfterSec: retryAfter}
	}
	return RateLimitResult{Allowed: true, Limit: r.limit, Remaining: r.limit - count}
}

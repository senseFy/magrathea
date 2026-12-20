# ADR-010: Gateway and Web Boundary

- Status: Accepted
- Date: 2026-07-12

## Context

Browser code cannot keep an application's vendor key secret from its users. Some applications
instead let each user supply their own key and send requests directly to their chosen vendor.

## Decision

The host chooses the composition. `magrathea-web-client` always uses a Gateway. Kotlin JS and
experimental Wasm hosts can instead depend on individual direct Provider modules. Neither path
falls back to the other. On both paths `magrathea-storage-web` stores session and checkpoint
envelopes in IndexedDB without Gateway or vendor credentials.

### Direct Provider with a user-supplied key (BYOK)

- The host explicitly registers the adapter and supplies a `CredentialProvider`. Only the user's
  own key may enter the page. Page scripts can read it, even when it lives only in memory.
- The host binds each key to a trusted endpoint and checks vendor policy and CORS support. The
  SDK does not add vendor browser opt-in headers automatically or proxy failed requests.
- Direct invocations do not have Gateway replay, remote cancellation, audit, or quota guarantees.

### Gateway

- Gateway `exact-v3` is a dedicated, strict wire protocol with its own DTOs and codec. Typed
  model-audience Tool images cross this boundary only as uploaded attachment references.
- Stream creation and cancellation use an authenticated HTTP control plane. Events use sequenced
  Server-Sent Events with bounded replay, reconnect, idempotency, and terminal-state validation.
- A canonical `Completed` event is authoritative and ends Provider collection immediately. Replay
  remains available for at least the advertised stream lease.
- After replay eviction, a bounded tombstone retains only the request fingerprint and terminal
  category. Completed and permanent failures fail closed; cancelled and retryable failures permit
  a new physical invocation. Reusing an idempotency key with a different request remains a conflict.
- Persisted cancellation may abandon work by authenticated request ID without requiring a retained
  stream descriptor.
- Runtime resume reuses the Gateway invocation identity to reattach to the existing durable stream.
- The server resolves a browser-supplied model reference to server-owned Provider configuration,
  endpoint, and credential. Browser requests cannot set an upstream endpoint, credential, or
  arbitrary Provider header.
- Browser requests carry only Provider-neutral reasoning intent. The server resolves trusted model
  capabilities and exact Provider wire values.
- The browser composition routes each session's Provider/model reference through the same Gateway
  boundary, so changing Provider does not require a new browser client or expose a direct adapter.
- Owner, tenant, request, session, stream, and idempotency identities are validated at every public
  boundary. Cookie sessions require CSRF protection; bearer authorization remains an explicit host
  option.
- Attachments are uploaded separately and enter generation only as owner/tenant-authorized
  references.
- Quota, audit, authentication, model resolution, and attachment authorization are injected server
  ports. The SDK does not define an account system.

The reference coordinator stores streams and idempotency state in memory, so its guarantees are
limited to one process lifetime. Multi-replica or restart-safe deployments require a shared durable
coordinator implementation.

## Consequences

Use the Gateway for service-owned keys. A direct host must obtain the user's key again when the
page loses it. Browser tests exercise the published direct adapters against loopback fixtures;
the production sample and the cross-engine suite continue to exercise only the Gateway.

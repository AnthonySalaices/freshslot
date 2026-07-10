/**
 * Simulated "shared contract jar".
 *
 * <p>In the real-world version of this pattern these DTOs are NOT hand-written here:
 * they come from the application's released artifact (e.g. a {@code freshslot-api-contract}
 * jar published by the service's own build), so the suite always compiles against the
 * contract the deployed version actually shipped.
 *
 * <p>They are duplicated in-tree here only so this reference repo is self-contained.
 *
 * <p><b>Deliberate blind spot:</b> like any client binding, these DTOs ignore unknown
 * JSON fields and default missing ones — so a renamed or dropped field can pass every
 * DTO-based assertion. That is why 2–3 critical responses are ALSO asserted against
 * raw JSON Schemas that bypass the DTOs entirely (see the {@code contracts} tests and
 * the README section "Why raw-JSON schema assertions").
 */
package dev.freshslot.tests.dto;

# webCoRE MCP Server

The webCoRE MCP Server is an optional, parent-managed Hubitat child application. It provides a remote Model Context Protocol endpoint while the main webCoRE app remains authoritative for devices, pistons, variables, permissions, and cache lifecycle.

## Initial implementation status

The first vertical slice includes:

- Modern stateless Streamable HTTP requests for MCP `2026-07-28`.
- Legacy initialization and JSON result shapes for MCP `2025-11-25`.
- Independent Hubitat OAuth endpoint and optional additional bearer secret.
- Origin allowlisting and parent-controlled feature gates.
- Instance, device, and piston discovery.
- A parent-owned MCP-manageable device pool and dedicated `dev:mcp` grant.
- PistonSpec v1 compilation and validation.
- Creation of pistons containing generated logic.
- External piston execution.
- JSON resources for the PistonSpec reference, instance, devices, and pistons.

Expression-string compilation, piston updates/patches, destructive operations, complete execution correlation, and the remaining telemetry surface are planned follow-up phases.

## Installation

1. Install or update the main webCoRE app, webCoRE Piston app, and optional webCoRE MCP Server app code. OAuth must be enabled for both the main and MCP app types.
2. Open the main webCoRE app, then open **Settings → MCP Server**.
3. Enable the companion and select the devices MCP may manage. This pool does not expose those devices to pistons by itself.
4. Enable only the required read, authoring, execution, device-write, and network-action permissions.
5. Tap **Done**. The main app creates one MCP child for that webCoRE instance.
6. Open the MCP child under the parent app. Copy its local or cloud endpoint and, when enabled, its additional bearer secret.

Each webCoRE parent instance has a separate MCP child, OAuth endpoint, bridge capability, settings, and audit context.

## Authentication

The endpoint URL contains the Hubitat OAuth `access_token` required by Hubitat endpoint routing. Treat the entire URL as a secret.

By default, requests must also include:

- `Authorization: Bearer <secret shown in the MCP child>`

The bearer secret and OAuth endpoint can be rotated independently from the child settings page. Browser requests that include `Origin` are accepted only when that exact origin appears in the child allowlist. Non-browser MCP clients usually omit `Origin`.

This initial implementation does not host a complete MCP OAuth 2.1 authorization server. It uses Hubitat OAuth endpoint protection plus the additional bearer secret.

## Parent and child permission boundary

Connection behavior belongs to the MCP child. Domain authority belongs to the parent webCoRE app.

The child cannot grant itself devices or mutate piston children directly. Every operation crosses a versioned parent bridge, and the parent rechecks the current child identity, bridge capability, feature permission, device scope, and native piston definition.

Device access uses three sets:

- `mcpManageableDevices`: parent-authorized maximum pool MCP may manage.
- `dev:mcp`: devices currently enabled for pistons through MCP.
- All `dev:*` settings: the complete union currently available to webCoRE pistons.

Removing the MCP grant does not remove another category's authorization of the same device.

## Initial tools

Availability is determined by parent permissions.

- `webcore.instance.get`
- `webcore.device.list`
- `webcore.device.access.update`
- `webcore.piston.list`
- `webcore.piston.get`
- `webcore.piston.logic.validate`
- `webcore.piston.create`
- `webcore.piston.execute`

`webcore.piston.execute` can cause real device actions.

## PistonSpec v1

PistonSpec is the semantic authoring format used by agents. The MCP server compiles it to the same native root, statement, condition, restriction, task, operand, variable, and option maps consumed by webCoRE Piston.

The root accepts:

- `version`: currently `1`.
- `name`: piston name.
- `description`.
- `options`.
- `variables`.
- `restrictions`.
- `restrictionsOperator` and `restrictionsNot`.
- `statements`.

Initial statement kinds:

- `action`
- `if`
- `do`
- `on`
- `while`
- `repeat`
- `for`
- `each`
- `every`
- `switch`
- `break`
- `exit`

Initial operand kinds:

- `constant`
- `duration`
- `devices`
- `deviceAttribute`
- `variable`
- `argument`
- `virtualDevice`
- `preset`
- `expression`

Use opaque device IDs returned by `webcore.device.list`. Action statements own the device list; their tasks provide `command` and typed `arguments`.

The initial expression operand accepts an advanced `nativeExpression` tree. Compilation of readable expression source strings is the next authoring phase. Constants, variables, device attributes, triggers, comparisons, branches, loops, timers, and device commands are already compiled by this vertical slice.

The complete live reference is available as the MCP resource `webcore://schema/piston-spec/v1`.

## Safety notes

- Validate logic with `webcore.piston.logic.validate` before creation.
- Piston authoring is disabled by default in the parent.
- Network-capable tasks are independently disabled by default.
- The parent rejects devices not currently authorized to webCoRE.
- Failed creation attempts remove the partially-created piston child.
- An optional idempotency key prevents duplicate piston creation during retries.
- The dashboard remains the final compatibility view: generated pistons use the existing `setup()` and `$dlr` normalization path.

# 0008: The administration service is a separate member of the network

**Status:** accepted, December 2026

## Context

A dashboard needs an HTTP server, users, and history. Inside of a Minecraft server it would share its fate, open a port there, and run once per server.

## Decision

A separate process joins the network with the same core, as type `STANDALONE`. It uses the HTTP server of the JDK, and a dashboard without a build step or external scripts. It can read, record history and switch the maintenance mode, and nothing else.

## Consequences

- ServerCore works without it.
- It can run on another machine behind a reverse proxy, which adds HTTPS.
- History has gaps while it is stopped.
- No console access and no control of processes, which would need rights on the machines.

# Connect a remote MCP client with OAuth

[한국어](remote-mcp-clients.ko.md) · [Documentation index](guide.md)

Use this guide to connect an MCP client that cannot run the local client hook, such as a cloud or browser-based assistant, to your
ledger. The client signs in through the built-in OAuth 2.1 authorization server of the MCP server, and the owner approves each
connection in the admin web. Clients with the local hook keep using `ledger.mcp.token` and `_hostAttestation` as described in the
[agent integration guide](client-hooks.md); both kinds of client work side by side.

OAuth is off in every installation until you turn it on. Every setting named here is described in the
[configuration reference](installation.md#configuration).

## Before you begin

- The MCP server and the admin web are reachable from the internet under their own `https` host names through your reverse proxy,
  and you installed them with `--mcp-host=<host>` and `--admin-host=<host>`. See
  [Reaching the servers from outside](installation.md#reaching-the-servers-from-outside). This guide uses `mcp.example.com` and
  `admin.example.com`.
- You can sign in to the admin web as the owner, and you can run `ledger-server-tool` on the server.
- You know the redirect URI of the client, unless it registers itself (dynamic client registration, step 4). A redirect URI is
  an `https` address, or a loopback address `http://127.0.0.1`, `http://[::1]` or `http://localhost`, without a fragment. A custom
  URI scheme such as `com.example.app:/callback` is not accepted.

## 1. Turn on OAuth on the MCP server

1. Prepare the folder of the signing key. Only the account of the MCP server uses it; keep it outside the attachment directory and outside
   the secret directory.
   - On Linux, the MCP service may write only the paths of its `ReadWritePaths`, so create the folder and add it there with a
     drop-in file, which an installer run leaves in place:

     ```sh
     sudo install -d -o veridger -g veridger -m 0700 /var/lib/veridger/oauth-keys
     sudo mkdir -p /etc/systemd/system/veridger.service.d
     printf '%s\n' '[Service]' 'ReadWritePaths=/var/lib/veridger/oauth-keys' | sudo tee /etc/systemd/system/veridger.service.d/oauth-keys.conf
     sudo systemctl daemon-reload
     ```

   - On Windows, choose a folder that the account of the MCP server (`NT SERVICE\<name>` with virtual accounts) can write, for example below the data folder of the installation.
2. Add these settings to `local.yaml` in the settings folder of the installation (`/etc/veridger` on Linux,
   `C:\ProgramData\veridger\etc` on Windows):

   ```yaml
   ledger:
     mcp:
       oauth:
         enabled: true
         public-url: https://mcp.example.com/mcp
         authorization-url: https://admin.example.com/oauth/authorize
         key-directory: /var/lib/veridger/oauth-keys
   ```

   - `ledger.mcp.oauth.public-url` is the address of `/mcp` as the client reaches it. Its origin, `https://mcp.example.com`, is the
     issuer of the tokens.
   - `ledger.mcp.oauth.authorization-url` is the address of `/oauth/authorize` on the admin web as your browser reaches it.
   - `ledger.mcp.oauth.key-directory` is the folder of the signing key. The server keeps it readable by the service account only
     and creates a key in it when it starts.
3. Keep the defaults of the other `ledger.mcp.oauth.*` settings unless you have a reason to change them: access tokens live
   `15m`, an approved connection lives `30d` from the approval, and dynamic client registration is off.
4. Restart the MCP server (`systemctl restart veridger` on Linux, `Restart-Service veridger` on Windows).

**Check:** the authorization server metadata answers through the proxy, and its `issuer` is `https://mcp.example.com`:

```sh
curl -fsS https://mcp.example.com/.well-known/oauth-authorization-server
```

## 2. Turn on the OAuth pages of the admin web

1. Add these settings to the same `local.yaml`:

   ```yaml
   ledger:
     admin:
       oauth:
         enabled: true
         mcp-resource-url: https://mcp.example.com/mcp
   ```

   `ledger.admin.oauth.mcp-resource-url` is the same address as `ledger.mcp.oauth.public-url`. A connection request for any other
   resource is refused.
2. Restart the admin web (`systemctl restart veridger-admin` on Linux, `Restart-Service veridger-admin` on Windows).

**Check:** after you sign in, **OAuth clients** (`/oauth`) shows the OAuth screens of the admin web as on, and the protected MCP resource
`https://mcp.example.com/mcp`.

## 3. Let the OAuth paths through the proxy

The client signs in by itself, so the proxy must not ask it for a user sign-in on these paths of `mcp.example.com`, and must pass the
`Authorization` header unchanged:

- `/mcp`
- `/.well-known/oauth-protected-resource` and the paths below it
- `/.well-known/oauth-authorization-server`
- `/.well-known/jwks.json`
- `/oauth/token` and `/oauth/revoke`
- `/oauth/register`, only if you turn on dynamic client registration

The admin web pages `/oauth/authorize` and the consent pages are opened only in your browser, so they may stay behind your sign-in
of the proxy.

**Check:** a request to `/mcp` without a token reaches the MCP server and is answered `401` with a `WWW-Authenticate` header that
names `resource_metadata`:

```sh
curl -sS -o /dev/null -D - -X POST https://mcp.example.com/mcp
```

## 4. Register the client

Choose one of the two ways.

### Register the client yourself

1. Open **OAuth clients** (`/oauth`) in the admin web, press **+ Register client**, enter the client name and its redirect URIs (one per line, at most 10), choose
   the token endpoint authentication, and press **Register client**. Or run on the server:

   ```sh
   ledger-server-tool oauth-client-add "Remote assistant" https://assistant.example.com/oauth/callback
   ```

2. Copy the client ID (`oc_…`) into the client. A confidential client (`--auth-method=client_secret_post` or
   `client_secret_basic`) also gets a client secret, which is shown only once.

A redirect URI must match exactly, with two exceptions: a redirect URI on `http://127.0.0.1` or `http://[::1]` also matches a request on any other port
(RFC 8252), for clients that pick a free port on each sign-in; and a manually registered `https://` client may use a trailing single-segment wildcard `/*` after a fixed path prefix (for example `https://oauth-redirect.googleusercontent.com/r/*`), which matches one path segment without query or fragment. Active manually registered clients can be edited on **OAuth clients** (`/oauth`) without rotating their client ID or secret (recorded as `OAUTH_CLIENT_EDITED`).

### Let the client register itself

Some clients register themselves with `POST /oauth/register` (dynamic client registration, RFC 7591). Anyone who reaches the MCP
server can then register a client with any name, so this is off by default.

1. Set `ledger.mcp.oauth.dcr-enabled: true` in `local.yaml`, optionally with `ledger.mcp.oauth.dcr-max-clients` (default `100`), and
   restart the MCP server.
2. Pass `/oauth/register` through the proxy (step 3).

Each registration is recorded in the owner audit trail as `OAUTH_CLIENT_ADDED` by `dcr:anonymous`. A registered client still gets no
token until you approve it. The cleanup deletes a dynamically registered client that has had no code and no token family for
`ledger.mcp.oauth.prune-retention`.

**Check:** `ledger-server-tool oauth-client-list` lists the client.

## 5. Connect and approve

1. In the client, add a remote MCP server with the address `https://mcp.example.com/mcp`. The client finds the authorization server
   by itself and opens the admin web in your browser.
2. Sign in to the admin web if it asks you to. The consent page shows:
   - the host that your browser sends the approval to: approve only if you started this connection and expect this host;
   - a warning when the client registered itself: its name is what it says about itself and has not been checked;
   - the requested scopes: `mcp:tools` calls the ledger tools, and `offline_access` lets the client renew its access without
     asking you again until the connection expires or is revoked.
3. Check the **Session author ID**. It is the identity of the connection in the ledger, `oauth:` followed by a name; the page
   suggests one. Use one author per client so that each one keeps its own history and grants.
4. Optionally choose project permissions. Each project is a closed group; open it to choose what this connection may read (`read`) or change there.
   Without any project permission the connection can only call `ledger_whoami`. Start from a preset (**View**, **Author**, **Review** or a
   saved one) and change single permissions, or save your choice as a preset. If the session author already holds permissions, they stay
   with their expiry: approval only adds the chosen ones that it does not have, and it takes none away. Take permissions away on
   **Session grants** (`/grants`).
5. Press **Approve connection**, or **Deny**. The browser returns to the client.

**Check:** the client calls `ledger_whoami`, and the answer names the session author you chose and its grants. The connection is
listed under **Connections (token families)** on `/oauth` and by `ledger-server-tool oauth-grant-list`.

## 6. Change what a connection may do

The connection acts as its `oauth:` session author. Its reads (`read` scope, including MCP resources and prompts) and writes need live grants of that author, exactly like a hook
session, and the independent review rules hold for it too. Grant or revoke project permissions on **Session grants** (`/grants`)
at any time; the change applies to the next call.

An OAuth client does not send `_hostAttestation`: the server already knows its author from the access token, so reads and writes are bound to
that author and its grants. A `_hostAttestation` value sent by an OAuth client is checked as a host attestation and refused, and the
`oauth:` authors belong to OAuth connections only: a host attestation that names one is refused with `AUTHOR_ID_FORMAT`.

## 7. End a connection

- Revoke one connection: press **Revoke…** in its row under **Connections (token families)** and confirm, or run
  `ledger-server-tool oauth-grant-list` and `ledger-server-tool oauth-grant-revoke <family-id>`.
- Revoke a client and every connection it has: press **Revoke…** in its row under **Registered clients** and type its name, or run
  `ledger-server-tool oauth-client-revoke <client-id>`.

Both take effect at once for calls: the next read or write call of the connection is answered `401`. An event stream the
connection keeps open ends when the server next sends on it, at the next notification or keep-alive ping
(`ledger.mcp.keep-alive-interval`, every 30 seconds by default). Revoking
something that is revoked already is refused (`NO_LIVE_OAUTH_GRANT`, `NO_LIVE_OAUTH_CLIENT`) and changes nothing.

A client renews its access token with its refresh token, and each refresh token works once. If an earlier refresh token is used
again, or two processes of a client refresh with the same token at the same moment, the server ends the whole connection, and the
client has to ask for your consent again. This is deliberate: a refresh token that is used twice may have been copied.

## Changing token lifetimes from `/oauth`

By default, the MCP server issues access tokens for `15m` and refresh-backed connections for `30d` (or the values set in `local.yaml` under `ledger.mcp.oauth.access-token-ttl` and `ledger.mcp.oauth.refresh-token-ttl`).

The owner can override both values directly on the **OAuth clients** (`/oauth`) page under **Token lifetimes**:

- **Allowed ranges**: access token TTL `1m`–`24h`, refresh token TTL `5m`–`365d`, and refresh token TTL must be strictly longer than access token TTL. Duration strings use units `s`, `m`, `h`, or `d` (for example `15m`, `6h`, `30d`). The upper bounds are there because a copied token works until it expires: an access token is checked by its signature, and a connection renews itself without asking you.
- **Precedence**: a saved database policy (`oauth_token_policy`) overrides `local.yaml`. Clicking **Reset to server config** clears the database override and restores `local.yaml` / built-in defaults.
- **When changes take effect**: the MCP server caches the database policy for up to 5 seconds, so changes take effect within 5 seconds for newly issued or refreshed tokens without restarting the MCP server. Existing tokens, retired signing-key verification windows (retained for at least the 24h upper bound or the configured `access-token-ttl`), and existing connections keep their already-issued expiration.
- **Audit**: every update or reset is recorded in `owner_audit` as `OAUTH_TTL_SET` with the previous and new lifetimes and the owner identity.

## 8. Replace the signing key

Do this when the key file may have been exposed, or on your own schedule.

1. Note the key ID: the name of the key file in `ledger.mcp.oauth.key-directory` without `.ed25519`. It is also the `kid` in
   `https://mcp.example.com/.well-known/jwks.json`.
2. Delete the key file from the folder and restart the MCP server. Keep no copy: the database holds the public key of every key,
   so the old key still verifies the access tokens that it signed, and a new key signs from now on.
3. Retire the old key:

   ```sh
   ledger-server-tool oauth-key-retire <key-id>
   ```

   The old key verifies its tokens for 24h or `ledger.mcp.oauth.access-token-ttl`, whichever is longer, then leaves the key set and never signs
   again. The retirement is recorded in the owner audit trail as `OAUTH_KEY_RETIRED`. The key that signs is refused
   (`OAUTH_KEY_ACTIVE`).

Connections continue across the change: their next refresh gets a token signed with the new key. Keep the key folder out of every
backup that holds the database (see [Back up and restore](operations.md#back-up-and-restore)).

## Attachments from a remote client

A remote client needs no `ledger-cli` for its evidence. It gives a text to `artifact_begin` in one call, and where its environment may
reach the MCP host name (add it to the allow list of the environment), it sends files with one plain `PUT` each. The steps are in
[attachments](mcp.md). Sending files needs `ledger.attachments.transfer.url`, which `--mcp-host` sets.

A client without any HTTP path to the server sends file bytes with `artifact_chunk` only if the owner sets `ledger.attachments.transfer.mcp-chunks` to `true`; otherwise it is refused with
`ARTIFACT_MCP_CHUNK_DISABLED`.

## Troubleshooting

| What you see | What it means and what to do |
|---|---|
| The MCP server does not start: `ledger.mcp.oauth.public-url, authorization-url, and key-directory are required when OAuth is enabled; the URLs use https (plain http for a loopback host only)` | A setting of step 1 is missing, or an address uses plain `http` for a host that is not loopback, or has a query or fragment. |
| The MCP server does not start: `ledger.mcp.oauth durations must be positive, refresh-token-ttl must exceed access-token-ttl, and prune-retention must be at least 15m` or `ledger.mcp.oauth.dcr-max-clients must be between 1 and 10000` | Correct the named setting. |
| The admin web does not start: `ledger.admin.oauth.mcp-resource-url must be an https URL (plain http for a loopback host only) without query, fragment, or user information` | Set it to the address of `ledger.mcp.oauth.public-url`. |
| `OAUTH_SIGNING_KEY_UNUSABLE` | A file in the key folder is not a usable key: it lacks a line, holds no `Ed25519` key pair, or its name does not match its key. Move the file out of the key folder and restart the MCP server: when no usable key is left, the start makes a new one, and the database keeps verifying the tokens the old key signed. Then retire the old key, whose ID is the file name without `.ed25519` ([step 8](#8-replace-the-signing-key)). |
| `OAUTH_KEY_STORAGE_UNSAFE` | The key folder or a key file is a link, is not a folder or a regular file, or cannot be made readable by the service account only. Use a plain folder of the service account. |
| `OAUTH_KEY_STORAGE_IO_ERROR` | The key folder could not be read or written. Check the disk, the path and, on Linux, `ReadWritePaths`. |
| The client cannot find the authorization server, or `/.well-known/oauth-authorization-server` answers `404` | OAuth is off on the MCP server, or the proxy does not pass the path (step 3). |
| `POST /oauth/register` answers `404` | Dynamic client registration is off. Register the client yourself, or turn it on (step 4). |
| `POST /oauth/register` answers `503` with `temporarily_unavailable` | `ledger.mcp.oauth.dcr-max-clients` live clients are registered. Revoke the ones you do not use, or wait for the cleanup. |
| Registering a client is refused with `OAUTH_REDIRECT_URI_INVALID` | A redirect URI is not `https` or a loopback `http` address, has a fragment, or uses a custom URI scheme. |
| The browser shows `404` at `/oauth/authorize` | `ledger.admin.oauth.enabled` is off, or the client ID is not registered or is revoked. |
| The browser shows an error at `/oauth/authorize` for the redirect URI, the code challenge or the resource | The redirect URI is not one of the client's, the client did not use PKCE with `S256`, or it asked for a resource other than `ledger.admin.oauth.mcp-resource-url`. |
| The client receives `access_denied` | You pressed **Deny**. Start the connection again from the client. |
| The token endpoint answers `invalid_grant` | The authorization code was older than 120 seconds, was used already or came with another redirect URI; or a refresh token was used again and the connection ended. Connect again (step 5). |
| The token endpoint answers `invalid_client` | The client secret or the authentication method does not match the registration, or the client is revoked. |
| The client receives `invalid_scope` | The client asked for a scope other than `mcp:tools` and `offline_access`, or, on a refresh, for a scope that the connection was not granted. |
| The client has no refresh token and asks for consent every `15m` | It did not ask for `offline_access`. |
| `/mcp` answers `403` with `insufficient_scope` | The token does not carry `mcp:tools`. |
| `/mcp` answers `401` after the connection worked | The access token expired and the client did not renew it, or the connection or the client was revoked, or the connection reached `ledger.mcp.oauth.refresh-token-ttl`. Connect again. |
| A read or write returns `SESSION_NOT_GRANTED` | The session author has no live grant (`read` or the required write/review scope) for that project. Grant it on **Session grants**. |
| A read or write of an OAuth client returns `HOST_ATTESTATION_REQUIRED` or an attestation error such as `ATTESTATION_MALFORMED` | The client connected with `ledger.mcp.token` instead of OAuth, or it sent `_hostAttestation`. Connect through OAuth and leave `_hostAttestation` out. |
| `ledger-server-tool` answers `NO_LIVE_OAUTH_CLIENT`, `NO_LIVE_OAUTH_GRANT` or `OAUTH_KEY_ACTIVE` | The client or connection does not exist or is revoked already, or the key still signs. Check `oauth-client-list` and `oauth-grant-list`; replace the key before you retire it. |

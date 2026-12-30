# Management API

**English** | [한국어](admin-api.ko.md) · [Documentation Index](guide.md)

The admin web answers JSON below `/api`, so that a script does what the owner does in the [admin console](administration.md#admin-web) or
with the commands of [`ledger-server-tool`](administration.md#ledger-server-tool). This reference describes the authentication, the rules that every
endpoint shares, and the endpoints. The changes of this API follow the [compatibility rules](compatibility.md#version-numbers).

## Authentication

The API is for the owner. How a request authenticates depends on `ledger.admin.sign-in`:

| `ledger.admin.sign-in` | `Authorization: Bearer <admin token>` | Session of the signed-in owner |
|---|---|---|
| `token` | reads and writes | reads and writes |
| `passkey`, `oidc` | reads; a write is `403` with the code `FORBIDDEN` | reads and writes |

- The admin token is the value of `ledger.admin.token`. A request with the token needs no CSRF token.
- A session is the one of the sign-in page. Its writes need the header `X-CSRF-TOKEN` with the value of `props.app.csrf` in the data
  that a page of the console carries (the JSON in its element `<script data-page="app">`). Without it the answer is `403` with the code `CSRF_REJECTED`.
- The token of the agents (`AGENT_TOKEN_FORBIDDEN`) and a CI token (`UNAUTHORIZED`) are refused with `401`.
- Until a JDBC driver is registered, the API is closed.

The audit trail names who changed something: `token:owner` for the admin token, or the passkey or the OpenID Connect account of the
session.

```bash
# header.txt holds one line, "Authorization: Bearer <admin token>", and only its owner can read it
curl --header @header.txt --header "Accept: application/json" "http://localhost:8865/api/codes?group=PROJECT_KIND"
```

Keep the token out of the command line and out of the shell history. From another computer, use the `https` address of the admin web.

### Re-authentication

These requests need a re-authentication, as the same actions of the console do:

- `POST /api/oauth-grants/revoke-all`
- `PUT /api/rule-sets/{setCode}/all-projects`
- `POST /api/rule-sets/{setCode}/publications` for a set of every project

A request with the admin token as its bearer, where that token may write, proves itself and needs nothing more. A session
re-authenticates in the console, for example on the `/oauth` page: with the passkey, the OpenID Connect provider or, where the owner
signs in with the token, by entering the token again. The re-authentication counts for five minutes and for one action. A
request that is refused for what it says (`400`) or for the state of the record (`409`) does not use it up. Without it the answer is
`403` with the code `REAUTH_REQUIRED`.

## Common rules

- **Format.** Requests and answers are JSON in UTF-8. Send `Content-Type: application/json` with a body, and `Accept: application/json`
  always. Field names are in camelCase, times are ISO-8601 in UTC.
- **Methods.** `GET` reads, `POST` adds (`201`) or does an action such as `…/revoke` (`200`), `PUT` and `PATCH` change, `DELETE` removes a
  link.
- **Unknown fields.** A field that the request does not have, for example a misspelled one, is refused with `400` and named in
  `errors[].path`.
- **Conflicts.** A change that depends on what you read asks for it: a `version`, an `expectedDraftRev`, an `expectedName` or a `shown`.
  Without it the answer is `400`. When the record changed after you read it, the answer is `409` and nothing is saved: read it again
  and decide again.
- **Secrets.** A secret that the server makes is in one answer only, the one of the request that made it. The API does not issue the
  one-time codes that register a passkey; `ledger-server-tool passkey-code` does.
- **Size.** A request larger than `ledger.admin.max-request-size` (64 KB by default) is refused with `413` and the code
  `PAYLOAD_TOO_LARGE`. The endpoints that take a [rule document](#work-rules) accept more, and so does the console form that
  saves the review guidelines (`/reviews/guidelines`), which has room for its 200,000 characters.

### Errors

An error is a problem detail (RFC 9457, `application/problem+json`):

```json
{
  "status": 400,
  "detail": "nameKo: is required",
  "code": "VALIDATION_FAILED",
  "errors": [{"path": "nameKo", "reason": "is required", "allowed": []}]
}
```

| Field | Content |
|---|---|
| `code` | the reason for a program; decide by it and not by the text |
| `detail` | the reason for a person, in the language of `Accept-Language` (English or Korean) |
| `errors` | for `VALIDATION_FAILED`: each refused field. `path` is its name as in the request (`attributes[0].name` inside a list), `allowed` lists the values of a closed set |
| `details` | more about a conflict or a refusal, for example the record that it concerns |
| `traceId` | the identifier of the request, to find it in the log of the server |

| Status | Meaning |
|---|---|
| `400` | an input is missing or not valid |
| `401` | the request is not signed in, or the token is refused |
| `403` | the sign-in may not do this, or a re-authentication or the CSRF token is missing |
| `404` | the record does not exist |
| `409` | the record has another state or version than the request expects, or exists already |
| `413` | the request is too large |

## Search and list filters

| Request | What it does | Answer |
|---|---|---|
| `GET /api/search?q=<text>` | searches issues, specifications, tasks and decision records of every project, newest first | `200`, `{"items": [...], "more": false}` |
| `GET /api/search?q=<text>&project=<id>` | searches one project, and the texts of its test cases as well | `200`, the same |

`q` is required and has at most 200 characters; a blank or longer one is `400`. It is found whatever its case, and `%`, `_` and
`\` stand for themselves. First come the records of every kind whose id contains it, those whose id ends with it before the
others; then, without repeats, the records that have it in their title or main texts (test cases only with `project`).
The answer holds at most 20 items, each `{"entity", "id", "title", "state", "projectId"}` with `entity` one of `issue`, `spec`,
`task`, `adr` and `test_case`. `more` is `true` when others match as well.

The list pages `/issues`, `/specs` and `/tasks` take a query parameter `q` of the same length: they keep the records whose title
or id contains it, whatever its case.

## Common codes

These requests do what the commands `codes` and `code-set` do.

| Request | What it does | Answer |
|---|---|---|
| `GET /api/codes` | lists the codes of every group | `200`, `{"codes": [...]}` |
| `GET /api/codes?group=<group>` | lists the codes of one group | `200`, `{"codes": [...]}` |
| `POST /api/codes` | adds a code | `201`, the code |
| `PUT /api/codes/{group}/{code}` | changes a code | `200`, the code |

A code is never deleted. Set the state of one that is no longer used to `INACTIVE`.

| Field | Required | Value |
|---|---|---|
| `group`, `code` | yes, of an addition | the group and the code; a change has them in its address |
| `version` | yes, of a change | the `version` of the code that you read |
| `nameKo` | yes | the Korean name |
| `nameEn` | no | the English name; without it the Korean one is used |
| `descriptionKo`, `descriptionEn` | no | the descriptions; a change without them removes them |
| `sortOrder` | no | the place in the list; an addition without it gets `100`, a change keeps it |
| `state` | no | `ACTIVE` (the default) or `INACTIVE` |
| `direction` | no | `CANONICAL` or `GIVEN`; an addition without it is `CANONICAL`, a change keeps it |
| `attributes` | no | the columns `atrb01` to `atrb10`; one that is left out keeps its value, `""` clears it |
| `confirmReactivation` | when a change makes an `INACTIVE` code `ACTIVE` | `true` |
| `confirmImpact` | when a change of a column alters how the program works, for example `atrb01` of a `PROJECT_KIND` | `true` |

`PUT` replaces the names, the descriptions and the state. Send the values that stay as well:

```json
{"version": 3, "nameKo": "소프트웨어", "nameEn": "Software", "sortOrder": 10}
```

The answer has the new `version`. A change with an older one is `409` with the code `VERSION_CONFLICT`, and an addition of a code that
exists is `409` with the code `DUPLICATE_KEY`.

## Projects

These requests do what the commands `project-add` and `project-attr-set` do.

| Request | What it does | Answer |
|---|---|---|
| `POST /api/projects` | adds a project | `201`, `id`, `code`, `title`, `displayName`, `active`, `version` |
| `GET /api/projects/{projectId}/attributes` | shows the attributes of a project | `200`, `version`, `project`, `attributes` |
| `PATCH /api/projects/{projectId}/attributes` | changes attributes of a project | `200`, the same as the `GET` |

### Add a project

```json
{
  "id": "my-project",
  "code": "MYPROJ",
  "title": "My project",
  "displayName": "My project",
  "attributes": [{"name": "kind", "values": ["software", "data"], "main": "software"}]
}
```

`id`, `code` and `title` are required. Without `displayName` the project is shown by its code. An attribute that is left out has its
default. When one value is refused, the project is not added. An `id` or a `code` that exists is `409` with the code `DUPLICATE_KEY`.

### Change attributes

```json
{"version": 4, "attributes": [{"name": "test_cases", "values": ["Y"]}, {"name": "kind", "values": []}]}
```

- `version` is the one of the `GET`. A change with an older one is `409` with the code `CONCURRENT_MODIFICATION`.
- Only the attributes that you name change. `values` replaces all values of the attribute, and an empty list removes them. `values` is
  required, so that a request that lacks it removes nothing.
- `main` is the main value of an attribute that has several.
- In the answer, `values` are the values in effect. `byDefault` is `true` when the project stores none and the default applies.

## Session grants

These requests do what the commands `grants`, `grant` and `revoke` do.

| Request | What it does | Answer |
| --- | --- | --- |
| `GET /api/grants` | lists the live grants of every author | `200`, `{"grants": [...]}` |
| `GET /api/grants?author=<author>` | lists the live grants of one author; an empty `author` is refused | `200`, `{"grants": [...]}` |
| `POST /api/grants` | issues one grant per scope | `201`, `{"grantIds": [12, 13]}` |
| `POST /api/grants/revoke` | revokes live grants | `200`, `{"revoked": 2}` |

A grant in a list has `id`, `author`, `project`, `scope`, `expiresAt` (UTC, `null` for a grant without an end) and `note` (or `null`).

### Issue grants

```json
{
  "author": "claude:0f8f2c1e",
  "project": "my-project",
  "scopes": ["read", "task_create"],
  "expiresAt": "2027-01-31T18:00:00+09:00",
  "note": "for the release"
}
```

| Field | Required | Value |
| --- | --- | --- |
| `author` | yes | `<vendor>:<session-id>` |
| `project` | yes | the ID of the project |
| `scopes` | yes | at least one scope; an unknown one is refused, and the error lists the allowed ones |
| `expiresAt` | no | ISO-8601 with `Z` or an offset, later than now; leave it out for a grant without an end, an empty text is refused |
| `note` | no | at most 500 characters |

- `grantIds` follows the order of `scopes`. A scope that is named twice gets one grant.
- Granting a scope that is live already closes the old grant and issues a new one with the expiry and the note of this request.
- When one value is refused, no grant is issued.

### Revoke grants

| Body | What is revoked |
| --- | --- |
| `{"author": "…"}` | every live grant of the author |
| `{"author": "…", "project": "…"}` | those of one project |
| `{"author": "…", "project": "…", "scope": "…"}` | the one of a scope |

An empty `project` or `scope` is refused, so a variable that is not set does not revoke every grant of the author. A `scope` without a `project` is refused. `revoked` is the number of grants that were closed; it is `0` when none was live, for example when the request is sent again.

### Errors of session grants

| Status and code | Reason |
| --- | --- |
| `400 VALIDATION_FAILED` | an input is missing or not valid; `errors[].path` names the field |
| `403 AUTHOR_ID_FORMAT` | the author is not a session author |
| `404 NOT_FOUND` | there is no such project |
| `409 DUPLICATE_KEY` | another request granted the same scope at the same moment; read the grants and decide again |

## Host keys

These requests do what the commands `host-key-list`, `host-key-register` and `host-key-revoke` do.

| Request | What it does | Answer |
| --- | --- | --- |
| `GET /api/host-keys` | lists the live keys by label | `200`, `{"hostKeys": [...]}`, each with `label`, `fingerprint`, `registeredAt` and `registeredBy` |
| `POST /api/host-keys` | registers the public key of a client PC | `201`, or `200` when the key is live under this label already |
| `POST /api/host-keys/<fingerprint-or-label>/revoke` | revokes a live key; the request has no body | `200`, `label` and `fingerprint` |

### Register a key

1. Run `host-key <server>` of the hook on the client PC. It prints the server, the public key and the fingerprint.
2. Send what it printed, with a label that names the PC and the fingerprint that you read on that PC:

   ```json
   {
     "label": "work-pc",
     "publicKey": "server: ledger\npublic-key: MCowBQYDK2VwAyEA…\nfingerprint: 3f9a…",
     "fingerprint": "3f9a…"
   }
   ```

3. Check that the answer has `"created": true` and the `server` you expect.

- `publicKey` is the text of the public key alone or the three printed lines. It is not a path of a file on the server.
- Send only the public key. A private key is refused (`400`, path `publicKey`), and the server neither stores it nor writes it to its log.
- `fingerprint` is always required, also next to the three lines. Copy it from the screen of the PC and not from the message that brought you the key: the comparison finds a key that was replaced on the way. When it differs, the answer names the fingerprint of the key that you sent, and nothing is registered.
- Registering the same key under the same label again changes nothing (`200`, `"created": false`).
- `server` is `null` when only the key was sent.

### Errors of host keys

| Status and code | Reason |
| --- | --- |
| `400 VALIDATION_FAILED` | an input is missing or not valid; `errors[].path` names the field |
| `404 NOT_FOUND` | no live key has this fingerprint or label; also when it was revoked before |
| `409 DUPLICATE_KEY` | the key is live under another label, or the label has another live key; revoke that one first |

## OAuth

These endpoints do what the `oauth-*` commands of `ledger-server-tool` do.

| Request | Command | Body | Answer |
|---|---|---|---|
| `GET /api/oauth-clients` | `oauth-client-list` | – | `200` `clients`, `nextCursor` |
| `POST /api/oauth-clients` | `oauth-client-add` | `clientName`, `redirectUris`, `authMethod` (optional) | `201` `client`, `clientSecret` |
| `POST /api/oauth-clients/{clientId}/revoke` | `oauth-client-revoke` | none | `200` `clientId`, `revokedGrants` |
| `GET /api/oauth-grants` | `oauth-grant-list` | – | `200` `grants`, `nextCursor` |
| `POST /api/oauth-grants/{familyId}/revoke` | `oauth-grant-revoke <family-id>` | none | `200` `familyId` |
| `POST /api/oauth-grants/revoke-all` (**re-authentication required**) | `oauth-grant-revoke --all` | `reason` | `200` `revokedGrants` |
| `POST /api/oauth-keys/{keyId}/retire` | `oauth-key-retire` | none | `200` `keyId`, `outcome`, `retiredAt` |
| `POST /api/oauth-key-rotations` | `oauth-key-rotate` | `note` (optional; send `{}` without one) | `201` `id`, `requestedBy`, `requestedAt`, `note` |
| `GET /api/oauth-settings` | `oauth-setting` | – | `200` the stored settings, `shown` |
| `PATCH /api/oauth-settings` | `oauth-setting --state` | `opState`, `shown` | `200` the stored settings, `shown` |

**Re-authentication.** `POST /api/oauth-grants/revoke-all` needs a [re-authentication](#re-authentication), as on the `/oauth` page.
Without one no connection ends. The other endpoints of this section need none.

**While OAuth is off.** The endpoints answer the same whether `ledger.admin.oauth.enabled` is on or off, as the `/oauth` page and the
commands do: you can register clients before you switch OAuth on, and revoke what is left after you switch it off.

**Lists.** Both lists hold live entries only, newest first. `limit` is the number of entries per page: 50 when absent, 100 at most.
Send `nextCursor` as `cursor` to read the page that follows; it is `null` on the last page. A `cursor` that no answer gave is refused
with `400`. `GET /api/oauth-grants?clientId=<client-id>` lists the connections of one client.

**Client secret.** `authMethod` is `none` (the default), `client_secret_post` or `client_secret_basic`. With `none` the client is
public and `clientSecret` is `null`. Otherwise `clientSecret` is in this one answer only: the server keeps its hash. If the answer is
lost, revoke the client and register it again.

**Signing keys.** No answer holds a private key. The key that signs cannot be retired (`400`). `outcome` is `RETIRED`, or
`ALREADY_RETIRED` when the key was retired before and nothing changed. A rotation is a request that the MCP server fulfils at its next
start. While one waits, or within five minutes of the last one, another is refused with `409` and the code `OAUTH_KEY_ROTATE_LIMIT`.

**Settings.** The answer holds `opState`, `dcrEnabled`, `dcrMaxClients`, `pruneRetentionSeconds`, `dcrRedirectHosts`, `updatedBy`,
`updatedAt` and `shown`. These are the stored values, not the effective ones: `null` means that the configuration of the server
decides, and an `opState` of `ON` does not switch OAuth on when the configuration has it off.

To change the state, read the settings, then send `opState` (`PAUSED` or `OFF`) with the `shown` of that answer:

```json
{"opState": "PAUSED", "shown": "<shown of the last answer>"}
```

If the settings changed after you read them, the answer is `409` with the code `CHANGED_SINCE_READ` and nothing is saved: read them
again and decide again. `ON` is refused with `400`; set it on the `/oauth` page.

## Work rules

These endpoints do what the `rules-publish`, `rules-export`, `rules-import` and `rule-set` commands of `ledger-server-tool` do.

| Request | Command | Body | Answer |
|---|---|---|---|
| `GET /api/rule-sets` | `rule-set list` | – | `200` `ruleSets` |
| `POST /api/rule-sets` | `rule-set add` | `setCode`, `name` | `201` the set |
| `PUT /api/rule-sets/{setCode}/name` | `rule-set rename` | `name`, `expectedName` | `200` the set |
| `POST /api/rule-sets/{setCode}/retire` | `rule-set retire` | none | `200` the set |
| `PUT /api/rule-sets/{setCode}/all-projects` (**re-authentication required** for a set with published rules) | `rule-set all-projects` | `allProjects`, `reason`, `confirm` | `200` `setCode`, `affectedProjects` |
| `POST /api/projects/{projectId}/rule-sets` | `rule-set link` | `setCode`, `sortOrder` (optional) | `201` `affectedProject` |
| `DELETE /api/projects/{projectId}/rule-sets/{setCode}` | `rule-set unlink` | none | `200` `affectedProject` |
| `GET /api/rule-sets/{setCode}/publications/preview` | `rules-publish --dry-run` | – | `200` `draftRev`, `diff`, the number and the size of the rules per project |
| `POST /api/rule-sets/{setCode}/publications` (**re-authentication required** for a set of every project) | `rules-publish` | `expectedDraftRev`, `reason`, `confirm` (set of every project only) | `201` `setRevNo`, `setSha256`, `newVersions`, `affectedProjects` |
| `GET /api/projects/{projectId}/rules/export?lang=` | `rules-export` | – | `200` `rulesRev`, `rulesSha256`, `lang`, `content` |
| `POST /api/projects/{projectId}/rules/export/check` | `rules-export --check` | `content`, `lang` (optional) | `200` `matches`, `firstDifferentLine`, `lang` |
| `POST /api/rule-sets/{setCode}/imports/preview` | `rules-import --dry-run` | `content` | `200` `draftRev`, `items` |
| `POST /api/rule-sets/{setCode}/imports` | `rules-import` | `content`, `expectedDraftRev` | `201` `draftRev`, `items` |

`{setCode}` is the code of a shared set. The publication and import endpoints also take the set of a project, whose code is the
project code.

**Publish.** Read the preview, then publish what it showed:

1. `GET /api/rule-sets/{setCode}/publications/preview` answers `draftRev`, the rules that the drafts add, change and retire, and
   how many rules each project has afterwards.
2. `POST /api/rule-sets/{setCode}/publications` with that `draftRev`:

   ```json
   {"expectedDraftRev": 7, "reason": "Publish the reviewed rules"}
   ```

If a draft was staged, edited or published after the preview, the answer is `409` with the code `VERSION_CONFLICT` and nothing is
published: read the preview again. Without `expectedDraftRev` the answer is `400`. When the drafts change nothing, the answer is
`409` with the code `NO_CHANGE`.

**Sets of every project.** Making a set one of every project, taking that back, and publishing such a set need `confirm` with the
code of the set and a [re-authentication](#re-authentication) each. Without them nothing changes. A set that becomes one of every project loses its links to single projects.

**Rename.** `expectedName` is the name that you read. If the set has another name by now, the answer is `409` with the code
`CHANGED_SINCE_READ` and the name stays.

**Links.** `affectedProject` holds the new revision of the rules of the project. It is `null` when the set has published nothing, so
that no rule of the project changed. Without `sortOrder` the set comes after the linked sets.

**Export.** `content` is the Markdown document that `rules-export` writes to a file, in the language `lang` (`en`, the default, or
`ko`). The server writes no file. To check a document that you stored, send it as `content` to the check: it is compared byte by byte
in the language of its header. `firstDifferentLine` is `0` when it matches. The check changes nothing.

**Import.** An import adds a draft for each rule of `content` and publishes nothing. `expectedDraftRev` is the `draftRev` of the
preview, and a later change of the drafts is refused as for a publication. The `draftRev` in the answer is the one after the import.

- A document that an export wrote gives each of its rules back with its title, body, level, phases, role, kind, ADR, overridden rule
  and source quote, in the order of the document. The rules are new ones of the set and get new numbers. The rules of every set in the
  document are imported.
- When a line of such a document is not as an export writes it, or a rule is not valid in the set (for example an ADR of another
  project), the answer is `400` and no draft is added.
- In any other document each list item becomes a rule. The heading above it chooses its kind.

**Request size.** `content` holds at most 256 KiB of UTF-8; a larger document is refused with `400`. The two import endpoints and the
export check therefore accept a request that is 512 KiB larger than `ledger.admin.max-request-size`: a line break, a quote and a
backslash take two bytes in JSON. Send other characters as UTF-8 and not as `\uXXXX`, which can take more.

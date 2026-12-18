# monero-lws with `delete_accounts`

The watcher keeps no view key itself; it hands it to [monero-lws](https://github.com/vtnerd/monero-lws),
the scanner. Upstream monero-lws can set an account `inactive` or `hidden`, but cannot delete it: the
address and the private view key stay in its database. This directory builds a monero-lws that can
delete, so that «Disable tips» in the app really removes them.

## What is built

- **Base:** upstream release `v1.0.6`, commit `59bd4984b768eb349953bae7269c8b216f301c11` (file `UPSTREAM`,
  line 1). It is the newest release; patch 0001 applies to it unchanged.
- **`patches/0001-delete-accounts.patch`:** upstream pull request
  [#315](https://github.com/vtnerd/monero-lws/pull/315) «Add delete_accounts to monero-lws-admin», taken
  as it is (not merged upstream at the time of writing). In one database transaction it removes, per
  address: the account row with the view key, the address index, outputs, spends, key images,
  subaddresses, events, the account's webhooks and pending requests. A row that holds only the account
  id stays in the `hidden` list, so the id is never given to another account. The address can be added
  again and gets a new id.
- **`patches/0002-admin-rest-delete-accounts.patch`:** ours, one line. The pull request offers the
  command in the `monero-lws-admin` command line only; this adds it to the admin REST API as
  `POST <admin>/delete_accounts`, because the watcher talks to monero-lws through that API. The row
  sits after `/add_account`: the endpoint table is searched in sorted order.
- **`Dockerfile`:** upstream's Dockerfile of that release, changed in one place: the source is cloned at
  the fixed commit and the patches are applied, instead of copying the build context. The build runs
  upstream's unit tests, the new `delete_accounts` section included; a failing test fails the build.

## Build

```bash
./build.sh        # builds the image named in UPSTREAM, line 2 (monostr-lws:1.0.6-p1)
```

It builds Boost, the Monero libraries and monero-lws from source and takes a while (about a quarter of
an hour on 24 cores) and a good deal of memory, so build it on a workstation, not on a small server
that runs a node. monero-lws builds the Monero libraries without `-march` (`CMakeLists.txt`:
`set(ARCH "default")`), so the image is not tied to the CPU it was built on; copy it with
`docker save | ssh host docker load`. Whether it runs on a given host still has to be seen there:
the upstream v1.0.2 image died with SIGILL on one of our hosts, for a reason we do not know.

## The API

```
POST <admin>/delete_accounts
{"auth": "<admin key>", "params": {"addresses": ["<base58 address>", …]}}
```

Unknown addresses are skipped. An upstream monero-lws answers `404` to this path (v1.0.1:
`src/rest_server.cpp`, `get_endpoint` returns no handler for an unknown path and the connection
answers `not_found`); the watcher then falls back to `modify_account_status inactive`.

## Limits

- It is a database delete, not a secure erase: the bytes of a deleted key may remain in free pages of
  the LMDB file until they are overwritten.
- The row with only the account id remains (no address, no key).
- Log lines monero-lws wrote earlier are not touched.

## Verified

On 2026-12-18, image `monostr-lws:1.0.6-p1` built on a development machine (not the watcher host):

- Both patches applied cleanly in the build; upstream's unit test binary `monero-lws-unit`, which
  contains the `delete_accounts` section of patch 0001, ran in the build and exited with 0 (it prints
  nothing when all tests pass).
- `monero-lws-admin` on a throwaway database, no daemon, no network, with a public test address:

  | Command | Result |
  |---|---|
  | `add_account <address> <view key>` | `{"updated":["<address>"]}` |
  | `list_accounts` | the address under `active` |
  | `modify_account_status inactive <address>` | `{"updated":["<address>"]}` |
  | `delete_accounts <address>` | `{"updated":["<address>"]}` |
  | `list_accounts` | `{"hidden":[]}`: the address is in no list |
  | `debug_database` | `accounts_by_address` and `accounts_by_height,id` empty; one `hidden` row with id 1 and zeroed address; neither the address nor the view key occurs anywhere in the dump |
  | `delete_accounts <address>` again | `{"updated":[]}` |
  | `add_account <address> <view key>` again | accepted, the address is `active` again |

Not verified here:

- The REST endpoint `POST <admin>/delete_accounts` against a running daemon. The daemon opens its REST
  port only after it has synced with a monerod, so this needs a node: it is the first check on stagenet.
- Scanning, webhooks and memory use of v1.0.6 under real load, and that the image runs on the watcher
  host's CPU.
- A delete while the scanner is working on that account, outside upstream's unit test for it.

## Updating the base

1. Put the new commit and version in `UPSTREAM` line 1 and a new tag in line 2 (also in the compose
   files that name it).
2. `git apply --check` both patches on that commit; if upstream has merged #315, drop 0001 and keep
   only the REST row if it is still missing.
3. Build, run the checks under «Verified» again, test on stagenet first.
4. A newer monero-lws may change its database so that an older one cannot open it any more: copy the
   data volume before switching a live instance.

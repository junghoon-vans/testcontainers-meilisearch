# Releasing

This repository publishes separate release lanes for Testcontainers compatibility.

## Release Lanes

| Branch | Release tags | Purpose |
| --- | --- | --- |
| `1.x` | `v1.*` | Maintenance line for Testcontainers 1.x |
| `main` | `v2.*` | Active line for Testcontainers 2.x |

Snapshot deployments run on pushes to `main` and `1.x` only when the POM version ends with `-SNAPSHOT`. Stable releases follow the branch-specific procedures below.

Before releasing, make sure all release-scope PRs are merged into the target branch and move any intentionally deferred issues out of the milestone. Check whether the default Meilisearch image changed since the previous tag and call out any change in the release notes.

## Release v2 from `main`

1. In GitHub Actions, run [Release Finalization](.github/workflows/release-finalization.yml) from `main`. Enter the stable version without the `v` prefix and leave `dry_run` enabled. The workflow prepares the POM and README examples and runs `./mvnw -B -ntp verify` without pushing or publishing.
2. After the dry run passes, dispatch the same version from `main` with `dry_run` disabled. The workflow verifies and pushes the release commit, publishes to Maven Central, then creates the `v<version>` tag and publishes the GitHub Release. Do not manually create the tag or publish a GitHub Release to trigger v2 deployment.
3. Confirm that the GitHub Release is published and that the artifact resolves from Maven Central. The workflow pushes the next patch `-SNAPSHOT` to `main`; the README examples stay on the released version.

If a live run is interrupted after the release commit was pushed, rerun the original workflow run rather than dispatching from the new branch tip. If the workflow reports a `release-attempts/v<version>` reservation and the artifact is not public yet, check the Central Portal first. If a deployment is in progress, wait for publication before rerunning. Only remove the reservation branch if the Portal confirms no deployment exists or the failed deployment has been dropped.

## Release v1 from `1.x`

1. Prepare and verify a release PR on `1.x` with the stable POM version and matching README examples.
2. Publish a GitHub Release with a `v1.*` tag pointing to the release commit on `1.x`. The [legacy release workflow](.github/workflows/release.yaml) verifies the tag ancestry and build, then deploys to Maven Central.
3. After publication, open a post-release PR on `1.x` to advance the POM to the next patch `-SNAPSHOT`. Keep the README examples on the released version.

## Required Repository Secrets

Central Publishing requires these repository secrets:

- `CENTRAL_USERNAME`
- `CENTRAL_TOKEN`
- `GPG_PRIVATE_KEY`
- `GPG_PASSPHRASE`

A live v2 release also needs `RELEASE_TOKEN`, a repository-scoped fine-grained token with Contents read/write and Pull requests read permissions. Its owner must be able to push to `main` and create release tags and reservation branches. The dry run does not use these secrets.

## Documentation Site

This repository currently has no separate documentation site or documentation deployment workflow. Public documentation lives in `README.md` and Javadocs published with release artifacts.

If a standalone documentation site is added later, add the site build and deployment steps before documenting a docs deployment process here.

#!/usr/bin/env bash
set -euo pipefail

# Releases the version in build.sbt through a pull request, in two runs of this one command:
#
#   ./release-and-publish.sh     run 1: the local gates, then a pull request for the release
#                                commit and its CI. It stops there: review the pull request
#                                and merge it on GitHub, by merge commit, squash or rebase.
#   ./release-and-publish.sh     run 2: sees the merge, tags it, creates the GitHub release,
#                                waits for the Release workflow and publishes the crate.
#
#   ./release-and-publish.sh --merge | --squash | --rebase
#                                both in one run, without the review: once CI passes on the
#                                pull request the script merges it itself, by a merge commit,
#                                as one squashed commit, or by rebasing its commits onto main.
#
# The pull request's description is pr-description.md when that file exists in this
# directory, else this version's CHANGELOG section. Once the pull request carries it, the
# file is moved to tmp/pr-description-NN.md, NN the pull request's number. On a re-run a
# new pr-description.md replaces the open pull request's description.
#
# A run that finds its pull request still open, and no pr-description.md, changes nothing.
PR_DESCRIPTION="pr-description.md"
MERGE_METHOD=""
for arg in "$@"; do
  case "$arg" in
    --merge|--squash|--rebase)
      [ -z "$MERGE_METHOD" ] || { echo "ERROR: one of --merge, --squash, --rebase at most"; exit 1; }
      MERGE_METHOD=${arg#--} ;;
    *) echo "usage: $0 [--merge | --squash | --rebase]"; exit 1 ;;
  esac
done

# Read version from build.sbt — no hardcoding required
VERSION=$(grep -E 'ThisBuild\s*/\s*version\s*:=\s*"[^"]+"' build.sbt | grep -oE '"[^"]+"' | tr -d '"')
TAG="v$VERSION"
# Read early: the resume paths in check #2 publish the crate too, and they run before
# the lockstep assertion in check #5b.
CRATE_VERSION=$(grep -E '^version\s*=\s*"[^"]+"' rust/Cargo.toml | head -1 | grep -oE '"[^"]+"' | tr -d '"')

echo "==> Release: $TAG"

# 1. Version parsed successfully
[ -n "$VERSION" ] || { echo "ERROR: could not parse version from build.sbt"; exit 1; }

# Publish coordinates, likewise read from build.sbt, for the Central check below.
ORG=$(grep -E 'ThisBuild\s*/\s*organization\s*:=\s*"[^"]+"' build.sbt | grep -oE '"[^"]+"' | tr -d '"')
PROJECT=$(grep -E 'lazy val projectName\s*=\s*"[^"]+"' build.sbt | grep -oE '"[^"]+"' | tr -d '"')
SCALA_MAJOR=$(grep -E 'lazy val scala3\s*=\s*"[^"]+"' build.sbt | grep -oE '"[^"]+"' | tr -d '"' | cut -d. -f1)
ARTIFACT="${PROJECT}_${SCALA_MAJOR}"
CENTRAL_POM="https://repo1.maven.org/maven2/${ORG//./\/}/$ARTIFACT/$VERSION/$ARTIFACT-$VERSION.pom"

# Release notes come from the CHANGELOG section for this version, and travel in a FILE
# rather than as an argument: `gh` on Windows/MSYS2 is a wrapper around a native gh.exe,
# so a long `--notes` value hits CreateProcess's 32767-character command-line limit
# ("Argument list too long"). v0.16.0's section is ~107KB and died exactly there --
# after the tag push, before `cargo publish`. Also fails loudly on GitHub's own
# 125000-character body limit instead of surfacing an opaque API error.
notes_file() {
  local out chars
  # Relative path in the repo root, NOT /tmp: gh.exe is a native Windows binary and a
  # bare MSYS2 path like /tmp/x is not something it can be relied on to resolve, while a
  # relative path needs no translation at all. Removed by the caller; also gitignored, so
  # a script that dies mid-flight cannot leave a tracked stray.
  out=$(mktemp -p . uni-relnotes-XXXXXX)
  awk "/^## v$VERSION/{found=1; next} found && /^## v/{exit} found{print}" CHANGELOG.md > "$out"
  chars=$(wc -c < "$out")
  if [ "$chars" -gt 125000 ]; then
    echo "ERROR: release notes are $chars chars; GitHub's limit is 125000." >&2
    echo "       Trim the '## v$VERSION' CHANGELOG section, or summarize and link." >&2
    exit 1
  fi
  printf '%s' "$out"
}

# Publishes the Rust crate, idempotently: a version already on crates.io is immutable, so
# it is skipped rather than failed. Runs LOCALLY with the `cargo login` token -- unlike
# Sonatype, which goes through CI and has no crates.io credential -- which is why this
# lives in the script and not in release.yml.
#
# A function, not just a final step: v0.16.0 got its tag and its Sonatype publish while
# `gh release create` failed, and the resume path exited 0 straight after repairing the
# release -- so the crate was unreachable, and the next run would have refused with
# "already fully published". Every path that can finish a release now calls this.
publish_crate() {
  local crate
  crate=$(grep -E '^name\s*=\s*"[^"]+"' rust/Cargo.toml | head -1 | grep -oE '"[^"]+"' | tr -d '"')
  # crates.io's API policy 403s requests without a descriptive User-Agent -- and a 403
  # here would misread "already published" as "not yet", sending the run into a cargo
  # publish that dies on the immutable-version error instead of skipping.
  local api="https://crates.io/api/v1/crates/$crate/$CRATE_VERSION"
  if curl -sf --max-time 20 -A "uni-release-script (github.com/philwalk/uni)" "$api" >/dev/null 2>&1; then
    echo "==> crates.io already has $crate $CRATE_VERSION -- skipping cargo publish"
  else
    echo "==> Publishing $crate $CRATE_VERSION to crates.io..."
    (cd rust && cargo publish)
    echo "==> Published: https://crates.io/crates/$crate/$CRATE_VERSION"
  fi
}

# "Published" has to mean the artifacts are public and immutable, because that is
# the one state a re-release cannot recover from. Two signals, because neither is
# sufficient alone: Central is authoritative but lags the workflow by up to ~30
# minutes, and the workflow's own verdict is immediate but only covers publishes
# that went through CI.
# Takes the Release workflow's conclusion for this tag as $1.
already_published() {
  [ "$1" = "success" ] && return 0
  command -v curl >/dev/null 2>&1 && curl -sfI --max-time 20 "$CENTRAL_POM" >/dev/null 2>&1
}

# 2. Work out what a pre-existing remote tag actually means.
#
#    A first attempt can push the tag and still leave the release unfinished —
#    the CI test job fails, or the script dies before `gh release create`. Both
#    leave a tag naming a version that was never published to anyone, so simply
#    refusing to proceed would force a version bump to work around a CI failure
#    that left no trace in any registry. Instead, ask how far the attempt got.
MODE=fresh
TAG_REFS=$(git ls-remote --tags origin "refs/tags/$TAG" || true)
REMOTE_TAG_REF=$(printf '%s' "$TAG_REFS" | head -1 | cut -f1)     # ref value; a tag object if annotated
REMOTE_TAG_COMMIT=$(printf '%s' "$TAG_REFS" | tail -1 | cut -f1)  # the commit it resolves to

if [ -n "$REMOTE_TAG_REF" ]; then
  RUN=$(gh run list --workflow=release.yml --branch "$TAG" --limit 1 \
          --json status,conclusion -q '.[0] | "\(.status) \(.conclusion)"' 2>/dev/null || true)
  RUN_STATUS=${RUN%% *}
  RUN_CONCLUSION=${RUN##* }

  # Creating a missing GitHub release is purely additive, so it is safe whatever
  # the publish did — and it is the only repair for a run that died between the
  # tag push and `gh release create`. Handle it before any refusal below.
  if ! gh release view "$TAG" &>/dev/null; then
    echo "==> Tag $TAG already on remote but GitHub release missing — resuming from gh release create..."
    NOTES_FILE=$(notes_file)
    gh release create "$TAG" \
      --title "uni $VERSION" \
      --notes-file "$NOTES_FILE"
    rm -f "$NOTES_FILE"
    publish_crate
    echo "==> Done."
    exit 0
  fi

  # The tag and the release both exist, so the incomplete step is the publish.
  if already_published "$RUN_CONCLUSION"; then
    # The Scala artifact is out; the crate is a separate publish and may not be.
    publish_crate
    echo "ERROR: release $TAG already published to Maven Central -- bump the version first"
    exit 1
  fi

  if [ "$RUN_STATUS" = "in_progress" ] || [ "$RUN_STATUS" = "queued" ]; then
    echo "ERROR: the Release workflow for $TAG is still running — wait for it to finish"
    echo "       gh run watch \$(gh run list --workflow=release.yml --branch $TAG --limit 1 --json databaseId -q '.[0].databaseId')"
    exit 1
  fi

  # Re-pushing a tag at the same commit is a no-op and would not re-trigger
  # release.yml, so there has to be something new to move the tag onto.
  if [ "$REMOTE_TAG_COMMIT" = "$(git rev-parse HEAD)" ] && git diff --cached --quiet; then
    echo "ERROR: $TAG did not publish, and nothing new is committed or staged since."
    echo "       Fix the failure and commit, then re-run — the tag will move to it."
    exit 1
  fi

  MODE=resume
  echo "==> $TAG is on the remote but never published (run: ${RUN:-none});"
  echo "    new work exists — the tag will be moved forward to re-trigger the publish."
fi

# 3. Must be on main. A pull request merged on GitHub is picked up here.
[ "$(git branch --show-current)" = "main" ] || { echo "ERROR: not on main branch"; exit 1; }
git fetch --quiet origin main
AHEAD=$(git rev-list --count origin/main..HEAD)
BEHIND=$(git rev-list --count HEAD..origin/main)
RELEASE_BRANCH="release/$TAG"
if [ "$AHEAD" -gt 0 ] && [ "$BEHIND" -gt 0 ]; then
  # A squash or a rebase merge puts the release on origin/main as new commits, so local
  # main still holds the originals. When every local commit is in the merged pull request
  # and nothing is modified, local main has nothing origin/main lacks and follows it.
  MERGED_PR=$(gh pr list --head "$RELEASE_BRANCH" --base main --state merged --json number,mergedAt \
                -q 'sort_by(.mergedAt) | last // empty | .number')
  if [ -n "$MERGED_PR" ] && git diff --cached --quiet \
     && ! git diff --stat | grep -v "| 0" | grep -q . \
     && git fetch --quiet origin "pull/$MERGED_PR/head" \
     && git merge-base --is-ancestor HEAD FETCH_HEAD; then
    echo "==> Pull request #$MERGED_PR was merged by squash or rebase: main moves from"
    echo "    $(git rev-parse --short HEAD) to origin/main (the original commits stay on any branch that has them)"
    git reset --hard origin/main
    AHEAD=0
    BEHIND=0
  else
    echo "ERROR: main and origin/main have diverged ($AHEAD ahead, $BEHIND behind), and local main"
    echo "       holds work that is not in a merged release pull request. Reconcile them and re-run."
    exit 1
  fi
fi
if [ "$BEHIND" -gt 0 ]; then
  echo "==> Fast-forwarding main to origin/main..."
  git merge --ff-only origin/main
fi

# 4. No unstaged content changes (mode-only diffs are OK)
git diff --stat | grep -v "| 0" | grep -q . && { echo "ERROR: unstaged content changes present"; exit 1; }

# 5. CHANGELOG.md has an entry for this version
grep -q "## v$VERSION" CHANGELOG.md || { echo "ERROR: CHANGELOG.md missing '## v$VERSION' entry"; exit 1; }

# 5b. The Rust crate versions in lockstep with the library — both publish from
#     this run, and the crate's number says which uni release it mirrors. Checked
#     here, before any test or tag, so a forgotten Cargo.toml edit fails fast.
[ "$CRATE_VERSION" = "$VERSION" ] || {
  echo "ERROR: rust/Cargo.toml version ($CRATE_VERSION) != build.sbt version ($VERSION)"
  echo "       They publish in lockstep — update rust/Cargo.toml (and Cargo.lock via a build)."
  exit 1
}

# 5c. Every embedded script names THIS version. The doc harness (6c) compiles the
#     README/docs examples against `//> using dep org.vastblue:uni_3:<version>`; a stale
#     number there would quietly check them against an old published jar instead of the
#     one about to ship — and readers copy that line verbatim.
stale=$(grep -rn "using dep org.vastblue:uni_3:" README.md docs/*.md | grep -v "uni_3:$VERSION\b" || true)
[ -z "$stale" ] || {
  echo "ERROR: embedded scripts name a version other than $VERSION:"
  echo "$stale" | head -20
  echo "       jsrc/updateVersion.sc rewrites them (jsrc/ itself is not checked: some scripts pin an old version on purpose)"
  exit 1
}

# 5d. Which run this is. With commits (or staged changes) that origin/main lacks, the
#     release is still to be proposed: a pull request. With none, main already holds it
#     and the release is finished from here.
PR_URL=""
MERGED_HEAD=""
if [ "$AHEAD" -gt 0 ] || ! git diff --cached --quiet; then PHASE=propose; else PHASE=finish; fi

#     The local gates below ran in the run that opened the pull request, and CI ran on it,
#     so they are not repeated for the same content: a pull request already open for this
#     very commit, or a merged one whose content is what main now holds.
GATED=false
if [ "$PHASE" = "propose" ] && git diff --cached --quiet; then
  OPEN=$(gh pr list --head "$RELEASE_BRANCH" --base main --state open --json url,headRefOid \
           -q '.[0] // empty | "\(.url) \(.headRefOid)"')
  if [ "${OPEN##* }" = "$(git rev-parse HEAD)" ]; then
    GATED=true
    PR_URL=${OPEN%% *}
  fi
elif [ "$PHASE" = "finish" ]; then
  MERGED_HEAD=$(gh pr list --head "$RELEASE_BRANCH" --base main --state merged --json headRefOid,mergedAt \
                  -q 'sort_by(.mergedAt) | last // empty | .headRefOid')
  if [ -n "$MERGED_HEAD" ] && git cat-file -e "$MERGED_HEAD^{tree}" 2>/dev/null \
     && [ "$(git rev-parse "$MERGED_HEAD^{tree}")" = "$(git rev-parse 'HEAD^{tree}')" ]; then
    GATED=true
  fi
fi

if [ "$GATED" = "true" ]; then
  echo "==> The local gates already passed on this content — not repeated"
else
  # 6. Clean build and all tests must pass
  echo "==> Running clean test..."
  sbt clean test

  # 6b. The Rust crate publishes from this same commit (step 13), so it gates the
  #     release too — the same lint and test commands rust.yml runs, one
  #     definition, in the Makefile.
  echo "==> Running Rust lint and tests..."
  (cd rust && make lint && make test)

  # 6c. The example code in README.md and docs/*.md must compile AND run — every ```scala
  #     block is a shebang-led script, extracted, compiled with -Wunused:imports -Werror and
  #     run by checkDocScripts.sh, so a stale example (or a redundant import) cannot ship. The
  #     blocks resolve the dependency at $VERSION, which is not published yet, so the
  #     library is published to the local ivy repo first (cheap after `sbt test`).
  echo "==> Publishing $VERSION locally and compiling+running the doc scripts..."
  sbt publishLocal
  bash checkDocScripts.sh

  # 6d. The Rust examples embedded in rust/docs/*.md and rust/README.md must compile too:
  #     checkRustDocs.sh builds every ```rust block with a `fn main` in the
  #     uni-doc-examples crate, warnings denied.
  echo "==> Compiling the Rust doc examples..."
  bash checkRustDocs.sh
fi

# 7. Commit if anything is staged
if git diff --cached --quiet; then
  echo "==> Nothing staged — skipping commit"
else
  git commit -m "Release $TAG"
fi
HEAD_SHA=$(git rev-parse HEAD)

# Waits for the checks of pull request $1 to start, then for all of them to finish; fails
# when none starts within five minutes or any of them fails.
await_pr_checks() {
  local count tries=0
  while :; do
    count=$(gh pr checks "$1" --json name -q 'length' 2>/dev/null || true)
    [ "${count:-0}" -gt 0 ] && break
    tries=$((tries + 1))
    [ "$tries" -le 30 ] || { echo "ERROR: no CI check started on the pull request within 5 minutes"; return 1; }
    sleep 10
  done
  gh pr checks "$1" --watch --interval 30
}

# 8. The pull request gate: nothing reaches main, a tag or a registry until CI has passed on
#    this exact commit, and the pull request is where a failure is recorded and discussed.
#    The commit goes to release/$TAG (the script's own branch, so it is overwritten freely)
#    and a pull request into main is opened with the release notes, or the open one reused.
#    A failure stops here with nothing published: commit the fix on main and re-run, which
#    updates the same pull request.
if [ "$PHASE" = "propose" ]; then
  # A pull request body holds 65536 characters. A description file past that is refused
  # before anything is pushed; a CHANGELOG section past it is cut, and the GitHub release
  # (step 11) carries it whole.
  if [ -f "$PR_DESCRIPTION" ] && [ "$(wc -m < "$PR_DESCRIPTION")" -gt 65536 ]; then
    echo "ERROR: $PR_DESCRIPTION is $(wc -m < "$PR_DESCRIPTION") characters; a pull request body holds 65536."
    exit 1
  fi
  if [ -z "$PR_URL" ]; then
    echo "==> Pushing $RELEASE_BRANCH and opening its pull request..."
    git push --force origin "HEAD:refs/heads/$RELEASE_BRANCH"
    PR_URL=$(gh pr list --head "$RELEASE_BRANCH" --base main --state open --json url -q '.[0].url // empty')
  fi
  if [ -z "$PR_URL" ]; then
    if [ -f "$PR_DESCRIPTION" ]; then
      PR_URL=$(gh pr create --base main --head "$RELEASE_BRANCH" --title "uni $VERSION" --body-file "$PR_DESCRIPTION")
    else
      NOTES_FILE=$(notes_file)
      head -c 60000 "$NOTES_FILE" | iconv -c -f UTF-8 -t UTF-8 > "$NOTES_FILE.pr"
      PR_URL=$(gh pr create --base main --head "$RELEASE_BRANCH" --title "uni $VERSION" --body-file "$NOTES_FILE.pr")
      rm -f "$NOTES_FILE" "$NOTES_FILE.pr"
    fi
  elif [ -f "$PR_DESCRIPTION" ]; then
    echo "==> Replacing the description of $PR_URL with $PR_DESCRIPTION..."
    gh pr edit "$PR_URL" --body-file "$PR_DESCRIPTION"
  fi
  if [ -f "$PR_DESCRIPTION" ]; then
    mkdir -p tmp
    mv "$PR_DESCRIPTION" "tmp/pr-description-${PR_URL##*/}.md"
    echo "==> $PR_DESCRIPTION is the description of $PR_URL; kept as tmp/pr-description-${PR_URL##*/}.md"
  fi
  echo "==> Waiting for CI on $PR_URL ..."
  if ! await_pr_checks "$RELEASE_BRANCH"; then
    echo "ERROR: CI did not pass on $PR_URL"
    echo "       Nothing is tagged or published. Record the cause on the pull request, commit the"
    echo "       fix on main and re-run: the pull request is updated and checked again."
    exit 1
  fi

  if [ -z "$MERGE_METHOD" ]; then
    echo "==> CI passed on $PR_URL"
    echo "    Review it and merge it there (merge commit, squash or rebase), then run this"
    echo "    script again: it tags the merge and publishes."
    exit 0
  fi

  # 9. --merge, --squash or --rebase: GitHub merges the pull request that way, and local main
  #    follows it. The merge is refused unless the pull request still ends at the commit CI
  #    checked, and main moves only when origin/main then holds exactly that content.
  echo "==> Merging $PR_URL (--$MERGE_METHOD) ..."
  gh pr merge "$PR_URL" "--$MERGE_METHOD" --match-head-commit "$HEAD_SHA"
  git fetch --quiet origin main
  if [ "$(git rev-parse 'origin/main^{tree}')" != "$(git rev-parse "$HEAD_SHA^{tree}")" ]; then
    echo "ERROR: origin/main does not hold the content of $HEAD_SHA after the merge."
    echo "       Nothing is tagged or published. Reconcile main with origin/main and re-run."
    exit 1
  fi
  MERGED_HEAD=$HEAD_SHA
  git reset --hard origin/main
  HEAD_SHA=$(git rev-parse HEAD)
fi

# The release branch has served once main holds its commits, as they are or through the
# merged pull request. (GitHub may have deleted it at the merge.)
REMOTE_BRANCH_SHA=$(git ls-remote --heads origin "$RELEASE_BRANCH" | cut -f1)
if [ -n "$REMOTE_BRANCH_SHA" ] && { [ "$REMOTE_BRANCH_SHA" = "$MERGED_HEAD" ] \
     || git merge-base --is-ancestor "$REMOTE_BRANCH_SHA" HEAD 2>/dev/null; }; then
  git push origin --delete "$RELEASE_BRANCH"
fi

# 10. Tag (-f overwrites any local tag; remote is protected by check #2) and push the tag
git tag -f "$TAG"
echo "==> Pushing $TAG..."
if [ "$MODE" = "resume" ]; then
  # Moving the tag is what re-triggers release.yml. The lease pins the remote to
  # the ref inspected in check #2, so a tag pushed by someone else in the interim
  # aborts the push rather than being overwritten.
  git push --force-with-lease="refs/tags/$TAG:$REMOTE_TAG_REF" origin "$TAG"
else
  git push origin "$TAG"
fi

# 11. Extract this version's changelog section and create or refresh the GitHub release
NOTES_FILE=$(notes_file)
if [ "$MODE" = "resume" ]; then
  echo "==> Updating GitHub release $TAG..."
  gh release edit "$TAG" --title "uni $VERSION" --notes-file "$NOTES_FILE"
else
  echo "==> Creating GitHub release $TAG..."
  gh release create "$TAG" --title "uni $VERSION" --notes-file "$NOTES_FILE"
fi
rm -f "$NOTES_FILE"

echo "==> Done: https://github.com/$(gh repo view --json nameWithOwner -q .nameWithOwner)/releases/tag/$TAG"

# 12. Sonatype publish is triggered automatically by .github/workflows/release.yml
#     when the tag push (step 10) is received by GitHub — no manual sbt step needed.
#     The crate waits for it: a version on crates.io is immutable, so it is published
#     only after that workflow's tests and its Sonatype publish have succeeded for this
#     commit.
await_release_workflow() {
  local id tries=0
  while :; do
    id=$(gh run list --workflow=release.yml --branch "$TAG" --limit 5 --json databaseId,headSha \
           -q "[.[] | select(.headSha == \"$HEAD_SHA\")][0].databaseId // empty" 2>/dev/null || true)
    [ -n "$id" ] && break
    tries=$((tries + 1))
    [ "$tries" -le 30 ] || { echo "ERROR: the Release workflow did not start for $TAG within 5 minutes"; return 1; }
    sleep 10
  done
  gh run watch "$id" --exit-status --interval 30
}
echo "==> Waiting for the Release workflow of $TAG..."
if ! await_release_workflow; then
  echo "ERROR: the Release workflow did not succeed for $TAG — the crate is NOT published."
  echo "       Fix the failure, commit on main and re-run: the tag moves to the new commit."
  exit 1
fi

# 13. Publish the Rust crate ($CRATE_VERSION == $VERSION, asserted in check #5b).
publish_crate

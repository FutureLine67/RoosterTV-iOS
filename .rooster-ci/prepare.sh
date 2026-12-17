#!/usr/bin/env bash
set -euo pipefail

repo=$(jq -er .repository .rooster-upstream.json)
base=$(jq -er .commit .rooster-upstream.json)
branch=$(jq -r '.branch // ""' .rooster-upstream.json)
tag=${REQUESTED_TAG:-}
[[ "$repo" =~ ^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$ && "$base" =~ ^[0-9a-f]{40}$ ]]

git config user.name 'github-actions[bot]'
git config user.email '41898282+github-actions[bot]@users.noreply.github.com'
git remote add upstream "https://github.com/$repo.git"

if [[ -n "$branch" ]]; then
  [[ -z "$tag" ]] || { echo "::error::This app tracks an upstream branch."; exit 1; }
  source_ref="refs/heads/$branch"
  label="$branch"
else
  if [[ -z "$tag" ]]; then
    tag=$(gh api "repos/$repo/releases?per_page=30" |
      jq -r '[.[] | select(.draft == false)] | max_by(.published_at) | .tag_name // ""')
  fi
  [[ -n "$tag" ]] || { echo "::error::No published releases in $repo"; exit 1; }
  source_ref="refs/tags/$tag"
  label="$tag"
fi

git check-ref-format "$source_ref"
git fetch --depth=1 --no-tags upstream "$source_ref"
source=$(git rev-parse 'FETCH_HEAD^{commit}')
if [[ "$source" == "$base" ]]; then
  if [[ "$GITHUB_EVENT_NAME" == workflow_dispatch ]]; then
    echo "candidate=$(git rev-parse HEAD)" >> "$GITHUB_OUTPUT"
  fi
  exit 0
fi
relationship=$(gh api "repos/$repo/compare/$base...$source" --jq .status)
case "$relationship" in
  ahead) ;;
  behind|identical) echo "The current RoosterTV baseline is already at or beyond $label."; exit 0 ;;
  *) echo "::error::Upstream history diverged from the pinned source. Review the baseline before syncing."; exit 1 ;;
esac

head=$(git rev-parse --short=12 HEAD)
candidate_ref="refs/heads/upstream-sync/$source/$head"
existing=$(git ls-remote origin "$candidate_ref")
if [[ -n "$existing" ]]; then
  if [[ "$GITHUB_EVENT_NAME" == workflow_dispatch ]]; then
    echo "candidate=${existing%%$'\t'*}" >> "$GITHUB_OUTPUT"
  fi
  exit 0
fi

review="upstream-review-$source-$head"
if [[ "$GITHUB_EVENT_NAME" == schedule ]]; then
  # Only skip a known conflict for the exact same pair. Manual runs always retry.
  previous=$(gh api "repos/$GITHUB_REPOSITORY/actions/artifacts?name=$review&per_page=5" \
    --jq '[.artifacts[] | select(.expired == false)][0].workflow_run.id // empty')
  if [[ "$previous" =~ ^[0-9]+$ ]]; then
    echo "::warning::Upstream requires review. See run $previous. Re-run manually to retry."
    echo "[Review unresolved conflicts]($GITHUB_SERVER_URL/$GITHUB_REPOSITORY/actions/runs/$previous)" >> "$GITHUB_STEP_SUMMARY"
    exit 0
  fi
fi
git fetch --depth=1 --no-tags upstream "$base"
python3 -B .rooster-ci/test_policy.py
result=$(python3 -B .rooster-ci/sync_upstream.py "$source" "$label") || {
  status=$?
  if [[ $status == 3 && -f "$RUNNER_TEMP/upstream-review.txt" ]]; then
    echo "review=$review" >> "$GITHUB_OUTPUT"
    echo "## Manual merge required" >> "$GITHUB_STEP_SUMMARY"
    echo "The pin is unchanged. Review the conflict list in the run artifacts." >> "$GITHUB_STEP_SUMMARY"
    echo "::error::Unsafe merge stopped. Review upstream-review.txt."
  fi
  exit "$status"
}
candidate=${result%% *}
if git cat-file -e "$source:.gitattributes" &&
   git show "$source:.gitattributes" | grep -F 'filter=lfs' >/dev/null; then
  git lfs install --local
  git lfs fetch upstream "$source"
fi
git push origin "$candidate:$candidate_ref"
echo "candidate=$candidate" >> "$GITHUB_OUTPUT"
{
  printf 'Upstream: `%s @ %s`\n\n' "$repo" "$source"
  printf 'Candidate: [%s](%s/%s/compare/%s...%s)\n' "$label" "$GITHUB_SERVER_URL" "$GITHUB_REPOSITORY" "$head" "${candidate_ref#refs/heads/}"
} >> "$GITHUB_STEP_SUMMARY"

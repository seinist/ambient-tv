"""HTTP downloads for managed library pin discovery."""
import os
import shutil
import subprocess
import urllib.error
import urllib.request
from datetime import datetime, timezone
from functools import cache


class GitHubRateLimitError(RuntimeError):
    pass


@cache
def github_token() -> str:
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if token:
        return token
    gh = shutil.which("gh")
    if gh:
        try:
            result = subprocess.run(
                [gh, "auth", "token", "--hostname", "github.com"],
                stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True, timeout=5,
            )
            if result.returncode == 0:
                return result.stdout.strip()
        except (OSError, subprocess.TimeoutExpired):
            pass
    return ""


def download(url: str, *, user_agent: str, timeout: int) -> bytes:
    headers = {"User-Agent": user_agent}
    is_github_api = url.startswith("https://api.github.com/")
    token = github_token() if is_github_api else ""
    if is_github_api:
        headers["Accept"] = "application/vnd.github+json"
    request = urllib.request.Request(url, headers=headers)
    if token:
        # urllib does not forward these headers when following redirects.
        request.add_unredirected_header("Authorization", f"Bearer {token}")
    try:
        with urllib.request.urlopen(request, timeout=timeout) as response:
            return response.read()
    except urllib.error.HTTPError as error:
        remaining = error.headers.get("X-RateLimit-Remaining")
        retry = error.headers.get("Retry-After")
        if not is_github_api or error.code not in (403, 429) or not (
            error.code == 429 or remaining == "0" or retry or "rate limit" in str(error.reason).lower()
        ):
            raise
        message = f"GitHub API rate limit reached for {url}."
        reset = error.headers.get("X-RateLimit-Reset", "")
        if retry:
            message += f" Retry-After: {retry}."
        elif remaining == "0" and reset.isdecimal():
            timestamp = datetime.fromtimestamp(int(reset), timezone.utc)
            message += f" Limit resets at {timestamp:%Y-%m-%d %H:%M:%S UTC}."
        if not token:
            message += " Set GITHUB_TOKEN or GH_TOKEN, or sign in with gh auth login."
        raise GitHubRateLimitError(message) from error

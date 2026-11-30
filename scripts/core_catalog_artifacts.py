"""Bind catalog evidence to actual, nonexpired same-run Actions artifacts."""
import re

HEX = re.compile(r"[0-9a-f]{64}")
# download-artifact's JavaScript numeric IDs must round-trip exactly.
MAX_ARTIFACT_ID = (1 << 53) - 1
BUILD_NAME = re.compile(r"(?:core|candidate-[a-z0-9-]+)-[a-z0-9_]+-(?:arm64-v8a|armeabi-v7a|x86_64|x86)")


def require(condition, message):
    if not condition:
        raise ValueError(message)


def positive(value):
    return type(value) is int and value > 0


def artifact_reference(artifact_id, digest):
    """Normalize upload-artifact outputs (ID string and bare/prefixed digest)."""
    if isinstance(artifact_id, str) and re.fullmatch(r"[1-9][0-9]{0,19}", artifact_id):
        artifact_id = int(artifact_id)
    if isinstance(digest, str):
        digest = digest.removeprefix("sha256:")
    require(positive(artifact_id) and artifact_id <= MAX_ARTIFACT_ID
            and isinstance(digest, str) and HEX.fullmatch(digest),
            "Invalid Actions artifact identity")
    return {"id": artifact_id, "sha256": digest}


def inventory_entries(build_names, run, pages):
    """Validate the complete run-scoped REST listing before any proof download."""
    require(bool(build_names) and all(isinstance(name, str) and BUILD_NAME.fullmatch(name)
                                     for name in build_names), "Invalid catalog artifact name")
    require(isinstance(run, str) and re.fullmatch(r"[1-9][0-9]*", run), "Invalid catalog run")
    require(isinstance(pages, list) and pages, "Missing Actions artifact inventory")
    expected = set(build_names) | {"catalog-proof-" + name for name in build_names}
    found, ids = {}, set()
    count = None
    observed = 0
    for page in pages:
        require(isinstance(page, dict) and type(page.get("total_count")) is int
                and page["total_count"] >= 0 and isinstance(page.get("artifacts"), list),
                "Malformed Actions inventory page")
        if count is None:
            count = page["total_count"]
        require(count == page["total_count"], "Actions inventory changed during pagination")
        require(len(page["artifacts"]) <= 100, "Unexpected Actions inventory page size")
        for item in page["artifacts"]:
            require(isinstance(item, dict) and positive(item.get("id")) and isinstance(item.get("name"), str),
                    "Malformed Actions artifact")
            artifact_id, name = item["id"], item["name"]
            require(artifact_id not in ids, "Duplicate Actions artifact ID")
            ids.add(artifact_id)
            observed += 1
            if name not in expected:
                require(not name.startswith("catalog-proof-") and not BUILD_NAME.fullmatch(name),
                        f"Unexpected catalog artifact: {name}")
                continue
            require(name not in found, f"Duplicate catalog artifact: {name}")
            require(item.get("expired") is False and positive(item.get("size_in_bytes")),
                    f"Expired or empty catalog artifact: {name}")
            workflow_run = item.get("workflow_run")
            if workflow_run is not None:
                require(isinstance(workflow_run, dict) and positive(workflow_run.get("id"))
                        and str(workflow_run["id"]) == run, f"Wrong artifact run: {name}")
            digest = item.get("digest")
            require(isinstance(digest, str) and digest.startswith("sha256:"),
                    f"Missing server digest: {name}")
            found[name] = dict(artifact_reference(artifact_id, digest), size_in_bytes=item["size_in_bytes"])
    require(observed == count, "Incomplete paginated Actions inventory")
    missing = expected - found.keys()
    require(not missing, f"Missing {len(missing)} catalog artifacts: {', '.join(sorted(missing))}")
    return found


def proof_ids(build_names, run, pages):
    """Select immutable proof artifact IDs rather than mutable names."""
    found = inventory_entries(build_names, run, pages)
    return [found["catalog-proof-" + name]["id"] for name in sorted(build_names)]


def bind_inventory(evidence, pages):
    """Bind the uncompressed binary/report evidence to the uploaded ZIP identity."""
    builds = evidence.get("builds")
    require(isinstance(builds, dict) and builds and positive(evidence.get("build_count"))
            and evidence["build_count"] == len(builds), "Invalid catalog build inventory")
    found = inventory_entries(builds, evidence.get("run_id"), pages)
    bound = {}
    for name, row in builds.items():
        require(isinstance(row, dict) and isinstance(row.get("artifact_ref"), dict),
                f"Missing uploaded binary artifact reference: {name}")
        reference = row["artifact_ref"]
        actual = found[name]
        require(set(reference) == {"id", "sha256"} and positive(reference.get("id"))
                and reference == {key: actual[key] for key in ("id", "sha256")},
                f"Uploaded binary artifact differs from worker proof: {name}")
        bound[name] = dict(row, artifact_ref=actual, proof_artifact_ref=found["catalog-proof-" + name])
    return dict(evidence, builds=bound, artifact_inventory_bound=True,
                artifact_inventory_count=len(found))

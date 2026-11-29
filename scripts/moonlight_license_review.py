#!/usr/bin/env python3
"""Identify unresolved distribution-license risks from the actual runtime graph.

This produces evidence, never automatic legal approval. Known risks remain
blocking until the exact artifacts and the combination are separately reviewed.
"""
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET


def review(evidence):
    graph = json.loads((evidence / "resolved-dependencies.json").read_text())
    components = set(graph["components"])
    artifacts = graph["externalArtifacts"]
    missing = sorted(graph["missingPoms"])
    candidates = []
    for item in graph["poms"]:
        path = item["file"]
        if not path.startswith("poms/") or Path(path).name != path.removeprefix("poms/"):
            raise ValueError("invalid POM path")
        root = ET.parse(evidence / path).getroot()
        licenses = []
        for license in root.findall("./{*}licenses/{*}license"):
            licenses.append({"name": license.findtext("{*}name"), "url": license.findtext("{*}url")})
        candidates.append({"component": item["component"], "declared_licenses": licenses,
                           "status": "unverified_metadata" if licenses else "no_direct_license_metadata"})
    findings = []
    junrar = sorted(x for x in components if x.startswith("com.github.junrar:junrar:"))
    if junrar:
        findings.append({"id": "unrar-restriction", "severity": "blocking_review", "components": junrar,
                         "reason": "Upstream v8.1.2 UnRAR terms restrict reuse to recreate the RAR compression algorithm. GPLv3 combined distribution compatibility is not established.",
                         "source": "https://github.com/junrar/junrar/blob/v8.1.2/LICENSE",
                         "resolution": "Confirm actual resolved version and replace, obtain permission, or document lawful separation; do not assume same-process modularity is sufficient."})
    gms = sorted(x for x in components if x.startswith("com.google.android.gms:"))
    if gms:
        findings.append({"id": "google-play-services", "severity": "blocking_review", "components": gms,
                         "reason": "Verify redistribution terms and any GPL exception for each actual Google Play Services artifact.",
                         "resolution": "Review exact artifact license and legal combination; consider an open-source network backend."})
    findings.append({"id": "combined-source", "severity": "blocking_review",
                     "reason": "Moonlight source archive covers only its own inputs plus Ambient source. Other runtime/native dependencies and asset notices are not yet a complete corresponding-source package.",
                     "resolution": "Reconcile every shipped library, local AAR, native build input, runtime dependency and asset with licenses and corresponding sources."})
    return {"scope": "review candidates, not a license grant or automatic legal conclusion",
            "publication_clearance": "not_established",
            "runtime_components": sorted(components),
            "external_artifact_count": len(artifacts),
            "missing_poms": missing,
            "pom_license_candidates": sorted(candidates, key=lambda x: x["component"]),
            "findings": findings}


if __name__ == "__main__":
    print(json.dumps(review(Path(sys.argv[1])), indent=2, sort_keys=True))

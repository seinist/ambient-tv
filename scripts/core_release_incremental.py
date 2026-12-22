"""Plan incremental signed core releases against verified publication history."""
import argparse
import ast
import copy
import hashlib
from functools import lru_cache
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile

ROOT = Path(__file__).resolve().parents[1]
HEX = re.compile(r"[0-9a-f]{64}")
SHARED = ("core_build_policy.py", "core_acceleration_audit.py",
          "core_link_evidence.py", "check_elf_pages.py", "core_source_package.py", "core_vulkan_frame_contract.py")


def digest(value):
    return hashlib.sha256(value).hexdigest()


def key(entry):
    return entry["core"], entry["abi"]


@lru_cache(maxsize=12)
def parse_recipe(source):
    # Source text, not path or mtime, is the cache key. Treat the returned
    # tree as read-only; transformations must work on a copy.
    return ast.parse(source)


def recipe_tree(path):
    return parse_recipe(path.read_text())


def syntax(path):
    return recipe_tree(path).body


def semantic(nodes):
    return digest(ast.dump(ast.Module(body=nodes, type_ignores=[]), include_attributes=False).encode())


def named(node):
    if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
        return node.name
    if isinstance(node, ast.Assign) and len(node.targets) == 1 and isinstance(node.targets[0], ast.Name):
        return node.targets[0].id
    return None


def policy_fingerprint(job, root, legacy=False):
    core = job["core"]
    thinlto = core == "mupen64plus_next_gles3" and "-flto=thin" in job["cflags"].split()
    return cached_policy_fingerprint(core, job["profile"], thinlto,
                                     recipe_tree(root / "scripts/core_build_policy.py"), legacy)


@lru_cache(maxsize=256)
def cached_policy_fingerprint(core, profile, thinlto, tree, legacy):
    nodes = tree.body
    # Planner output is already included as the complete selected job.
    # Shared verification and dispatch code remains a conservative dependency.
    isolated = {"prepare_mupen_offsets", "prepare_snes_threading",
                "prepare_citra_cmake", "prepare_panda_cmake", "prepare_swan_cmake",
                "prepare_citra_android", "prepare_tic80_thinlto", "prepare_bsnes_hd_libco",
                "prepare_np2kai_android", "prepare_citra_soundtouch_o3", "prepare_scummvm_android",
                "prepare_openlara_android"}
    if not legacy:
        isolated.add("prepare_ppsspp_direct_vulkan_source")
    omitted = isolated | {"plan", "selection", "PROFILES"}
    common = [n for n in nodes if named(n) not in omitted]
    selected = set()
    if core == "citra2018":
        selected.add("prepare_citra_cmake")
    if core == "citra":
        selected.add("prepare_citra_android")
        if profile in {"o3", "o3-thinlto", "pgo-generate", "pgo-use", "optimized", "optimized-a57",
                       "citra-arm64-jit", "yabause-arm64-jit"}:
            selected.add("prepare_citra_soundtouch_o3")
    if core == "np2kai":
        selected.add("prepare_np2kai_android")
    if core == "openlara":
        selected.add("prepare_openlara_android")
    if core == "scummvm" and profile in {"thinlto", "o3-thinlto", "pgo-generate", "pgo-use", "optimized", "optimized-a57"}:
        selected.add("prepare_scummvm_android")
    if core == "tic80" and profile in {"thinlto", "o3-thinlto", "pgo-generate", "pgo-use", "optimized", "optimized-a57"}:
        selected.add("prepare_tic80_thinlto")
    if core == "bsnes_hd_beta" and profile in {"thinlto", "o3-thinlto", "pgo-generate", "pgo-use", "optimized", "optimized-a57"}:
        selected.add("prepare_bsnes_hd_libco")
    if core == "ppsspp" and not legacy:
        selected.add("prepare_ppsspp_direct_vulkan_source")
    if profile in {"o3", "thinlto", "o3-thinlto", "pgo-generate", "pgo-use", "optimized", "optimized-a57"}:
        if core == "panda3ds":
            selected.add("prepare_panda_cmake")
        elif core == "swanstation":
            selected.add("prepare_swan_cmake")
    if core == "mupen64plus_next_gles3" and thinlto:
        selected.add("prepare_mupen_offsets")
    if core == "snes9x2010" and profile in {"snes9x2010-threaded", "optimized", "optimized-a57", "pgo-generate", "pgo-use"}:
        selected.add("prepare_snes_threading")
    helpers = [n for n in nodes if named(n) in selected]
    if {named(n) for n in helpers} != selected:
        raise ValueError("Missing selected core recipe in fingerprint")
    return semantic(common + helpers)


def compatibility_patch_nodes(core, entry, executor):
    """Filter literal compatibility patches without executing recipe code.

    Only the existing small predicate expression language is supported.
    Unknown syntax keeps the full per-core patch list in the fingerprint.
    """
    definitions = {named(node): node for node in executor}
    def predicate(name, parameters):
        node = definitions.get(name)
        expected = ast.parse("def f(" + ", ".join(parameters) + "): pass").body[0].args
        if (not isinstance(node, ast.FunctionDef) or node.decorator_list
                or ast.dump(node.args) != ast.dump(expected)
                or len(node.body) != 1 or not isinstance(node.body[0], ast.Return)):
            raise ValueError("Unknown compatibility predicate")
        return node.body[0].value

    try:
        noods = predicate("noods_compatibility_patch", ("relative", "old"))
        remaining = predicate("remaining_compatibility_patch", ("core", "relative", "old"))
        def evaluate(node, values, allow_helper):
            if isinstance(node, ast.Name):
                if node.id not in values:
                    raise ValueError("Unknown compatibility variable")
                return values[node.id]
            if isinstance(node, ast.Constant):
                return node.value
            if isinstance(node, (ast.Set, ast.Tuple)):
                return ast.literal_eval(node)
            if isinstance(node, ast.BoolOp) and isinstance(node.op, (ast.And, ast.Or)):
                # Evaluate all branches to detect unknown syntax even when
                # one of the conditions would short-circuit in production.
                items = [evaluate(item, values, allow_helper) for item in node.values]
                return all(items) if isinstance(node.op, ast.And) else any(items)
            if isinstance(node, ast.Compare) and len(node.ops) == len(node.comparators) == 1:
                left = evaluate(node.left, values, allow_helper)
                right = evaluate(node.comparators[0], values, allow_helper)
                if isinstance(node.ops[0], ast.Eq):
                    return left == right
                if isinstance(node.ops[0], ast.In):
                    return left in right
            if isinstance(node, ast.Call) and not node.keywords:
                args = [evaluate(arg, values, allow_helper) for arg in node.args]
                if (allow_helper and isinstance(node.func, ast.Name)
                        and node.func.id == "noods_compatibility_patch" and len(args) == 2):
                    return evaluate(noods, dict(zip(("relative", "old"), args)), False)
                if (isinstance(node.func, ast.Attribute) and node.func.attr == "startswith"
                        and isinstance(node.func.value, ast.Name)
                        and node.func.value.id == "old" and len(args) == 1):
                    return values["old"].startswith(args[0])
            raise ValueError("Unknown compatibility expression")

        if not isinstance(entry, ast.List):
            return entry
        selected = []
        for element in entry.elts:
            path, old, new = ast.literal_eval(element)
            if not all(isinstance(value, str) for value in (path, old, new)):
                return entry
            if evaluate(remaining, {"core": core, "relative": path, "old": old}, True):
                selected.append(element)
        return ast.List(elts=selected, ctx=ast.Load())
    except (ValueError, TypeError, KeyError, AttributeError):
        return entry


def hotpath_fingerprint(core, root, compatibility_only=False):
    return cached_hotpath_fingerprint(
        core, recipe_tree(root / "scripts/core_hotpath_patches.py"),
        recipe_tree(root / "scripts/core_hotpath_remaining.py"), compatibility_only)


@lru_cache(maxsize=128)
def cached_hotpath_fingerprint(core, primary_tree, remaining_tree, compatibility_only):
    # Reuse the same result for every ABI with identical recipe inputs.
    primary = primary_tree.body
    remaining = remaining_tree.body
    tables = [n for n in remaining if named(n) == "PATCHES"]
    if len(tables) != 1 or not isinstance(tables[0].value, ast.Dict):
        raise ValueError("Unexpected core patch table")
    table = tables[0].value
    entries = {ast.literal_eval(k): v for k, v in zip(table.keys, table.values)}
    if len(entries) != len(table.keys):
        raise ValueError("Duplicate core patch keys")
    # New source optimizations may be appended as literal PATCHES["id"] +=
    # lists. Treat these exactly like entries in the original dictionary:
    # hash the ordered additions only for that core. Unknown top-level table
    # mutations conservatively invalidate all recipes.
    executor = []
    for node in remaining:
        if node is tables[0]:
            continue
        if (isinstance(node, ast.AugAssign) and isinstance(node.target, ast.Subscript)
                and isinstance(node.target.value, ast.Name) and node.target.value.id == "PATCHES"
                and isinstance(node.target.slice, ast.Constant)
                and isinstance(node.target.slice.value, str) and isinstance(node.op, ast.Add)
                and isinstance(node.value, ast.List)):
            name = node.target.slice.value
            if name not in entries or not isinstance(entries[name], ast.List):
                raise ValueError("Invalid appended core patch recipe")
            entries[name] = ast.List(elts=[*entries[name].elts, *node.value.elts], ctx=ast.Load())
            continue
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            if any(isinstance(n, ast.Name) and n.id == "PATCHES" for n in ast.walk(node)):
                return semantic(primary + remaining)
        executor.append(node)
    # The build policy checks SUPPORTED before running optional patches.
    # A changed or dynamically mutated registry must not reuse a binary
    # fingerprint calculated when that recipe was still enabled.
    registry = [n for n in primary if named(n) == "SUPPORTED"]
    if len(registry) != 1:
        return semantic(primary + remaining)
    value = registry[0].value
    if not (isinstance(value, ast.BinOp) and isinstance(value.op, ast.BitOr)
            and isinstance(value.left, ast.Set)
            and ast.dump(value.right) == ast.dump(ast.parse("set(PATCHES)", mode="eval").body)):
        return semantic(primary + remaining)
    try:
        extra = ast.literal_eval(value.left)
    except (ValueError, TypeError):
        return semantic(primary + remaining)
    if any(not isinstance(item, str) for item in extra):
        return semantic(primary + remaining)
    # These two legacy test exports are read-only projections of the already
    # fingerprinted SameBoy recipe. They do not mutate the registry. Accept
    # only the exact known assignments, and only while no production expression
    # consumes these aliases. Arbitrary registry reads/writes still fail closed.
    alias_nodes = {
        ast.dump(ast.parse(source).body[0])
        for source in (
            '_, SAMEBOY_AUDIO_OLD, SAMEBOY_AUDIO_NEW = PATCHES["sameboy"][0]',
            '_, SAMEBOY_OLD, SAMEBOY_NEW = PATCHES["sameboy"][1]',
        )
    }
    alias_names = {"SAMEBOY_AUDIO_OLD", "SAMEBOY_AUDIO_NEW", "SAMEBOY_OLD", "SAMEBOY_NEW"}
    aliases_unused = not any(isinstance(n, ast.Name) and isinstance(n.ctx, ast.Load)
                             and n.id in alias_names for n in ast.walk(primary_tree))
    for node in primary:
        if node is registry[0] or isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            continue
        if aliases_unused and isinstance(node, ast.Assign) and ast.dump(node) in alias_nodes:
            continue
        if any(isinstance(n, ast.Name) and n.id in {"SUPPORTED", "PATCHES"}
               for n in ast.walk(node)):
            return semantic(primary + remaining)
    if core not in extra and core not in entries:
        return semantic(primary + remaining) if core in {
            "bsnes", "mesen", "mednafen_pce_fast", "mednafen_supergrafx",
            "mednafen_ngp", "mednafen_wswan", "mednafen_vb", "mednafen_lynx"
        } else semantic(primary)
    # Common patch execution is shared; only the selected entry's source
    # replacement data is hashed, never the entire unrelated PATCHES table.
    common = [n for n in primary if named(n) in {"replace_once", "prepare_hotpaths", "patched_sources"} or isinstance(n, (ast.Import, ast.ImportFrom))]
    if core in entries:
        entry = entries[core]
        if compatibility_only:
            entry = compatibility_patch_nodes(core, entry, executor)
        return digest(json.dumps({"dispatch": semantic(common),
                                  "executor": semantic(executor),
                                  "patch": ast.dump(entry, include_attributes=False)}, sort_keys=True).encode())
    prefixes = {"bsnes": ("BSNES_", "prepare_bsnes"), "mesen": ("MESEN_",),
                "sameboy": ("SAMEBOY_",), "mednafen_pce_fast": ("PCE_",),
                "mednafen_supergrafx": ("SGX_",),
                "mednafen_ngp": ("FIXED_", "NGP_", "prepare_fixed_states"),
                "mednafen_wswan": ("FIXED_", "WSWAN_", "prepare_fixed_states"),
                "mednafen_vb": ("FIXED_", "VB_", "prepare_fixed_states"),
                "mednafen_lynx": ("FIXED_", "LYNX_", "prepare_fixed_states")}
    if core in prefixes:
        return semantic(common + [n for n in primary if named(n) and named(n).startswith(prefixes[core])])
    # No current patch (e.g. PicoDrive): keep conservative evidence for the
    # dispatch so a newly added recipe cannot silently reuse the old binary.
    return semantic(primary)


@lru_cache(maxsize=12)
def acceleration_recipe(tree):
    # Compile the exact rule table once per snapshot. Each job still executes
    # it in a fresh namespace so ABI/profile decisions cannot share state.
    nodes = tree.body
    rule_nodes = [n for n in nodes if named(n) in {"requirements", "AUDITED"}]
    if {named(n) for n in rule_nodes} != {"requirements", "AUDITED"}:
        raise ValueError("Unexpected acceleration rules")
    common = [n for n in nodes if named(n) not in {"requirements", "AUDITED"}]
    return compile(ast.Module(body=rule_nodes, type_ignores=[]), "<core-rules>", "exec"), semantic(common)


def acceleration_fingerprint(job, root):
    code, shared = acceleration_recipe(recipe_tree(root / "scripts/core_acceleration_audit.py"))
    namespace = {}
    exec(code, namespace)
    rules = namespace["requirements"](job["core"], job["abi"], job["profile"])
    return digest(json.dumps({"shared": shared,
                              "audited": job["core"] in namespace["AUDITED"],
                              "rules": rules}, sort_keys=True).encode())


def vulkan_fingerprint(core, root):
    return cached_vulkan_fingerprint(core, recipe_tree(root / "scripts/core_vulkan_frame_contract.py"))


@lru_cache(maxsize=128)
def cached_vulkan_fingerprint(core, tree):
    """Hash the chosen source patch and its actual global dependencies.

    Unknown dispatch shapes fall back to the full recipe, never to an
    incomplete key. Adding a simple branch for another core does not change
    the selected recipe or require rebuilding unrelated cores.
    """
    nodes = tree.body
    defined = [n for n in nodes if named(n)]
    definitions = {named(n): n for n in defined}
    if len(definitions) != len(defined):
        return semantic(nodes)
    dispatch = definitions.get("prepare_vulkan_frame_contract")
    table = definitions.get("CORE_SOURCES")
    if (not isinstance(dispatch, ast.FunctionDef) or dispatch.decorator_list
            or len(dispatch.body) != 1 or not isinstance(table, ast.Assign)
            or not isinstance(table.value, ast.Dict)):
        return semantic(nodes)
    def literal_entries(dictionary):
        if not isinstance(dictionary, ast.Dict):
            raise ValueError("Non-literal core mapping")
        result = {}
        for k, v in zip(dictionary.keys, dictionary.values):
            name = ast.literal_eval(k)
            if not isinstance(name, str) or name in result:
                raise ValueError("Invalid core mapping key")
            result[name] = (k, v)
        return result

    branches = {}
    software_entries = None
    branch = dispatch.body[0]
    while isinstance(branch, ast.If):
        test = branch.test
        if not (isinstance(test, ast.Compare) and isinstance(test.left, ast.Name)
                and test.left.id == "core" and len(test.ops) == 1
                and len(test.comparators) == 1 and len(branch.body) == 1):
            return semantic(nodes)
        comparator = test.comparators[0]
        if isinstance(test.ops[0], ast.Eq) and isinstance(comparator, ast.Constant) and isinstance(comparator.value, str):
            names = (comparator.value,)
        elif (isinstance(test.ops[0], ast.In) and isinstance(comparator, ast.Name)
              and comparator.id == "SOFTWARE_CORE_PATCHES" and software_entries is None):
            software_table = definitions.get("SOFTWARE_CORE_PATCHES")
            helper = definitions.get("prepare_direct_software_core")
            call = branch.body[0]
            if (not isinstance(software_table, ast.Assign) or not isinstance(helper, ast.FunctionDef)
                    or ast.dump(call, include_attributes=False) !=
                    ast.dump(ast.parse("prepare_direct_software_core(root, core)").body[0], include_attributes=False)):
                return semantic(nodes)
            # Narrowing the table is only safe if the dispatcher and helper
            # index the selected entry, rather than inspect the whole mapping.
            allowed = {id(comparator)}
            for subscript in ast.walk(helper):
                if (isinstance(subscript, ast.Subscript)
                        and isinstance(subscript.value, ast.Name)
                        and subscript.value.id == "SOFTWARE_CORE_PATCHES"
                        and isinstance(subscript.slice, ast.Name)
                        and subscript.slice.id == "core"):
                    allowed.add(id(subscript.value))
            for node in nodes:
                if any(isinstance(n, ast.Name) and isinstance(n.ctx, ast.Load)
                       and n.id == "SOFTWARE_CORE_PATCHES" and id(n) not in allowed
                       for n in ast.walk(node)):
                    return semantic(nodes)
            try:
                software_entries = literal_entries(software_table.value)
            except (ValueError, TypeError):
                return semantic(nodes)
            names = software_entries
        else:
            return semantic(nodes)
        for name in names:
            if name in branches:
                return semantic(nodes)
            branches[name] = branch.body[0]
        if not branch.orelse:
            break
        if len(branch.orelse) != 1 or not isinstance(branch.orelse[0], ast.If):
            return semantic(nodes)
        branch = branch.orelse[0]
    else:
        return semantic(nodes)
    try:
        sources = {name: v for name, (_, v) in literal_entries(table.value).items()}
    except (ValueError, TypeError):
        return semantic(nodes)
    if set(sources) != set(branches):
        return semantic(nodes)
    selected = branches.get(core)
    if software_entries is not None and core in software_entries:
        # The production helper indexes literal per-core maps by core ID.
        # Scope only that exact AST shape; unexpected changes use the full hash.
        scoped = dict(definitions)
        patch_table = copy.deepcopy(definitions["SOFTWARE_CORE_PATCHES"])
        k, v = software_entries[core]
        patch_table.value = ast.Dict(keys=[k], values=[v])
        scoped["SOFTWARE_CORE_PATCHES"] = patch_table

        class ScopeCoreMap(ast.NodeTransformer):
            def visit_Subscript(self, node):
                if (isinstance(node.value, ast.Dict) and isinstance(node.slice, ast.Name)
                        and node.slice.id == "core"):
                    entries = literal_entries(node.value)
                    if set(entries) != set(software_entries):
                        raise ValueError("Unexpected direct framebuffer mapping")
                    key_node, value_node = entries[core]
                    node.value = ast.Dict(keys=[key_node], values=[value_node])
                return self.generic_visit(node)

        try:
            scoped["prepare_direct_software_core"] = ScopeCoreMap().visit(
                copy.deepcopy(definitions["prepare_direct_software_core"]))
        except (ValueError, TypeError):
            return semantic(nodes)
        definitions = scoped
    # Include imports and any unnamed top-level statements conservatively.
    common = [n for n in nodes if named(n) is None]
    pending = [selected] if selected is not None else []
    if core in sources:
        pending.append(sources[core])
    # Include the dispatch signature even though unrelated branches are excluded.
    common.append(dispatch.args)
    used = set()
    while pending:
        node = pending.pop()
        for child in ast.walk(node):
            if isinstance(child, ast.Name) and isinstance(child.ctx, ast.Load):
                name = child.id
                if name in {"CORE_SOURCES", "prepare_vulkan_frame_contract"}:
                    return semantic(nodes)
                if name in definitions and name not in used:
                    used.add(name)
                    pending.append(definitions[name])
    relevant = common + [definitions[named(n)] for n in nodes if named(n) in used]
    if selected is not None:
        relevant += [selected, sources[core]]
    return semantic(relevant)


def compatibility_hotpath_cores(root):
    # Inspect the candidate tree rather than importing/executing it: the
    # publisher also fingerprints a freshly fetched main checkout.
    nodes = syntax(root / "scripts/core_build_policy.py")
    registry = [node for node in nodes if named(node) == "COMPATIBILITY_HOTPATH_CORES"]
    if len(registry) != 1:
        return None  # Unknown registry: hash all patch source inputs.
    # A literal assignment followed by an in-place update or mutation is
    # not a literal registry. Hash all patch inputs rather than accidentally
    # omit a compatibility patch that is active in the actual Default build.
    for node in nodes:
        if node is registry[0] or isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef)):
            continue
        if any(isinstance(n, ast.Name) and n.id == "COMPATIBILITY_HOTPATH_CORES"
               for n in ast.walk(node)):
            return None
    try:
        values = ast.literal_eval(registry[0].value)
    except (ValueError, TypeError):
        return None
    if not isinstance(values, set) or any(not isinstance(value, str) for value in values):
        return None
    return values


def melonds_port_files(root):
    """The OpenGL ES port of melonDS and every header it reaches; read, never executed."""
    path = root / "scripts/core_melonds_gles.py"
    files = {path.name: digest(path.read_bytes())}
    pending = set(re.findall(r"ambient_[a-z0-9_]+\.h", path.read_text()))
    while pending:
        path = root / "scripts/native_melonds" / pending.pop()
        if path.name not in files and path.is_file():
            files[path.name] = digest(path.read_bytes())
            pending.update(re.findall(r"ambient_[a-z0-9_]+\.h", path.read_text()))
    return files


def fingerprint(job, ndk, root=ROOT, legacy=False):
    # Shared toolchain/build/audit changes invalidate affected signed builds.
    # Core-specific source patches and NDK helpers are scoped to their core.
    workflow = (root / ".github/workflows/cores-build-shard.yml").read_text()
    start = workflow.index("      - name: Install NDK")
    end = workflow.index("      - uses: actions/upload-artifact", start)
    files = {p: digest((root / "scripts" / p).read_bytes()) for p in SHARED
             if p not in {"core_build_policy.py", "core_acceleration_audit.py", "core_vulkan_frame_contract.py"}}
    files["core_vulkan_frame_contract.py"] = (
        digest((root / "scripts/core_vulkan_frame_contract.py").read_bytes())
        if legacy else vulkan_fingerprint(job["core"], root))
    files["core_build_policy.py"] = policy_fingerprint(job, root, legacy=legacy)
    files["core_acceleration_audit.py"] = acceleration_fingerprint(job, root)
    compatibility = compatibility_hotpath_cores(root)
    if compatibility is None:
        files["hotpath"] = digest(b"".join((root / "scripts" / name).read_bytes() for name in
                                         ("core_hotpath_patches.py", "core_hotpath_remaining.py")))
    else:
        full_hotpaths = job["profile"] in {"core-hotpaths", "optimized", "optimized-a57", "citra-arm64-jit",
                                           "yabause-arm64-jit", "picodrive-sh2", "snes9x2010-threaded",
                                           "pgo-generate", "pgo-use"}
        if full_hotpaths or job["core"] in compatibility:
            files["hotpath"] = hotpath_fingerprint(job["core"], root,
                                                    compatibility_only=not full_hotpaths and not legacy)
    if job["profile"] in {"citra-arm64-jit", "yabause-arm64-jit"}:
        kind = "citra" if job["profile"].startswith("citra") else "yabause"
        files["jit_recipe"] = digest((root/"scripts"/f"core_{kind}_arm64.py").read_bytes())
        headers = (root/"scripts/native_core_candidates").glob("citra_*.h" if kind=="citra" else "sh2_*.h")
        for path in sorted(headers):
            files[path.name] = digest(path.read_bytes())
    if job["core"].startswith("vitaquake2") and not legacy:
        for path in sorted((root / "scripts/native_core_candidates").glob("vitaquake2_*.[ch]")):
            files[path.name] = digest(path.read_bytes())
    if job["core"] == "melondsds" and not legacy:
        files.update(melonds_port_files(root))
    build_recipe = workflow[start:end]
    # Preserve the old recipe identity for cores unaffected by these build fixes.
    if job["core"] != "sameboy":
        build_recipe = re.sub(r"(?m)^            # BEGIN SAMEBOY GENERATED SOURCES\n"
                              r"[\s\S]*?^            # END SAMEBOY GENERATED SOURCES\n", "", build_recipe)
    if job["core"] != "np2kai":
        build_recipe = re.sub(r"(?m)^          # BEGIN NP2KAI SUBMODULES\n"
                              r"[\s\S]*?^          # END NP2KAI SUBMODULES\n", "", build_recipe)
    if job["core"] != "cemu":
        build_recipe = re.sub(r"(?m)^            # BEGIN CEMU RATE LIMIT RETRY\n"
                              r"[\s\S]*?^            # END CEMU RATE LIMIT RETRY\n", "", build_recipe)
        build_recipe = build_recipe.replace('"${configure[@]}" -G', 'cmake -G')
    if not (job["core"] == "mupen64plus_next_gles3" and "-flto=thin" in job["cflags"].split()):
        # This source-specific launcher does not change any other build recipe.
        build_recipe = re.sub(r"(?m)^            # BEGIN MUPEN NATIVE OFFSET LAUNCHER\n"
                              r"[\s\S]*?^            # END MUPEN NATIVE OFFSET LAUNCHER\n", "", build_recipe)
        build_recipe = build_recipe.replace('NDK_CCACHE="$ndk_ccache"', 'NDK_CCACHE="${CORE_CCACHE:-}"')
    # The matrix can already carry its publication fingerprint. Do not
    # hash the fingerprint recursively when deriving a compiler-cache key.
    job = {k: v for k, v in job.items() if k not in {"fingerprint", "update_ref"}}
    payload = {"schema": 2 if legacy else 3, "ndk": ndk, "job": job,
               "build": digest(build_recipe.encode()), "files": files}
    return digest(json.dumps(payload, sort_keys=True, separators=(",", ":")).encode())


def profile_snapshot(root, profile, ndk):
    """Use the planner belonging to each checkout; compare the entire channel."""
    workflow = (root / ".github/workflows/cores.yml").read_text()
    versions = [match.group(1) for line in workflow.splitlines()
                if (match := re.fullmatch(r'  NDK_VERSION: "([^"]+)"\s*', line))]
    if versions != [ndk]:
        raise ValueError("Core NDK version changed on main")
    matrix = json.loads(subprocess.check_output(
        [sys.executable, str(root / "scripts/core_build_policy.py"), "plan",
         "--catalog", str(root / "cores/cores.json"), "--event",
         "workflow_dispatch" if profile in {"citra-arm64-jit", "yabause-arm64-jit"} else "push",
         "--ref", "refs/heads/main", "--publish", "true" if profile == "baseline" else "false",
         "--profile", profile], cwd=root,
        env={"PATH": os.defpath, "LC_ALL": "C", "PYTHONDONTWRITEBYTECODE": "1"}, text=True))
    jobs = matrix["include"]
    if not jobs or len({key(j) for j in jobs}) != len(jobs) or any(j["profile"] != profile for j in jobs):
        raise ValueError("Invalid current core profile catalog")
    return {key(j): fingerprint(j, ndk, root) for j in jobs}


def assert_current_recipe(root, current, profile, ndk):
    """Permit scheduling-only changes, never stale binaries or changed trust rules."""
    for path in ("cores/signing-public.pem", "scripts/core_release_incremental.py",
                 "scripts/core_channel_index.py", "scripts/core_verified_candidates.py",
                 "scripts/core_matrix_shards.py", "scripts/core_release_snapshot.py",
                 ".github/workflows/cores-build-shard.yml"):
        if (root / path).read_bytes() != (current / path).read_bytes():
            raise ValueError(f"Core release trust/planning rules changed on main: {path}")
    before = (root / ".github/workflows/cores.yml").read_text()
    after = (current / ".github/workflows/cores.yml").read_text()
    # Protect runner/checkout and publication logic outside the per-job fingerprint.
    for start, end in (("\n  build:\n", "\n  publish:\n"),
                       ("      - uses: actions/upload-artifact", "\n  build:\n")):
        def section(source):
            pos = source.index(start)
            return source[pos:source.index(end, pos)]
        if section(before) != section(after):
            raise ValueError("Core build runner/artifact contract changed on main")
    if before[before.index("\n  publish:\n"):] != after[after.index("\n  publish:\n"):]:
        raise ValueError("Core signing/publication rules changed on main")
    original = profile_snapshot(root, profile, ndk)
    latest = profile_snapshot(current, profile, ndk)
    changed = sorted(k for k in original.keys() | latest.keys() if original.get(k) != latest.get(k))
    if changed:
        details = ", ".join(f"{core}/{abi}" for core, abi in changed)
        raise ValueError(f"Core release inputs changed on main ({profile}): {details}; dispatch a fresh release")


def gh(*args):
    return subprocess.check_output(["gh", *args], text=True)


def release_asset_matches(asset, size, sha):
    """Treat a missing or inconsistent server asset as a required rebuild.

    Older releases may have no server digest; their bytes are independently
    checked during stage_reuse. A present contradictory digest is never reused.
    """
    return bool(asset and type(size) is int and size > 0 and
                type(asset.get("size")) is int and asset["size"] == size and
                (not asset.get("digest") or asset["digest"] == "sha256:" + sha))


def signed_history(repo, profile, desired, root=ROOT, latest_identity=None):
    from core_release_snapshot import MAX_CORE_ZIP_BYTES
    pages = json.loads(gh("api", "--paginate", "--slurp",
                          f"repos/{repo}/releases?per_page=100"))
    published = [r for page in pages for r in page if not r["draft"]]
    all_releases = {r["tag_name"]: r for r in published}
    if len(all_releases) != len(published):
        raise ValueError("Duplicate published release tags; retry history lookup")
    releases = [r for r in published if
                ((profile == "baseline" and not r["prerelease"] and r["tag_name"].startswith("cores-"))
                 or (profile != "baseline" and r["prerelease"] and
                     r["tag_name"].startswith(f"core-experiments-{profile}--")))]
    releases.sort(key=lambda r: (r.get("published_at") or "", r["id"]), reverse=True)
    records = {}
    latest_keys = None
    for release in releases:
        tag = release["tag_name"]
        assets = {a["name"]: a for a in release["assets"]}
        if len(assets) != len(release["assets"]):
            raise ValueError(f"{tag}: duplicate release assets")
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp)
            gh("release", "download", tag, "--repo", repo, "--dir", tmp,
               "--pattern", "manifest.json", "--pattern", "manifest.json.sig")
            subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(root / "cores/signing-public.pem"),
                            "-signature", str(directory / "manifest.json.sig"),
                            str(directory / "manifest.json")], check=True, stdout=subprocess.DEVNULL)
            raw = (directory / "manifest.json").read_bytes()
            from core_channel_index import strict_json
            manifest = strict_json(raw)
            signature_sha = digest((directory / "manifest.json.sig").read_bytes()) if latest_keys is None and latest_identity is not None else None
        if (type(manifest.get("version")) is not int or manifest["version"] != 1
                or manifest.get("tag") != tag or manifest.get("profile", "baseline") != profile):
            raise ValueError(f"{tag}: signed manifest channel mismatch")
        entries = manifest.get("cores")
        allowed_abis = {"arm64-v8a"} if profile == "optimized-a57" else {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
        if not isinstance(entries, list):
            raise ValueError(f"{tag}: invalid signed core list")
        keys = set()
        for e in entries:
            if (not isinstance(e, dict) or not isinstance(e.get("core"), str)
                    or not re.fullmatch(r"[a-z0-9_]{1,128}", e["core"])
                    or not isinstance(e.get("abi"), str) or e["abi"] not in allowed_abis
                    or e.get("asset") != f"{e['abi']}--{e['core']}_libretro_android.so.zip"
                    or not isinstance(e.get("sha256"), str) or not HEX.fullmatch(e["sha256"])
                    or type(e.get("size")) is not int or e["size"] <= 0):
                raise ValueError(f"{tag}: invalid signed asset")
            k = key(e)
            if k in keys:
                raise ValueError(f"{tag}: duplicate signed core entries")
            keys.add(k)
        if signature_sha is not None:
            latest_identity.update(tag=tag, manifest_sha256=digest(raw), signature_sha256=signature_sha)
        if latest_keys is None:
            latest_keys = keys
        for e in entries:
            k = key(e)
            if k not in desired or k in records:
                continue
            # Remember the newest signed entry even if its binary was removed;
            # never quietly reuse an older version of that core.
            expected = f"{k[1]}--{k[0]}_libretro_android.so.zip"
            asset = assets.get(expected)
            source_name = e.get("source_asset", "")
            source_tag = e.get("source_tag", tag)
            valid_source_tag = (isinstance(source_tag, str) and
                                re.fullmatch(r"[a-z0-9][a-z0-9-]{0,159}", source_tag))
            source_release = all_releases.get(source_tag, {}) if valid_source_tag else {}
            sources = [a for a in source_release.get("assets", []) if a["name"] == source_name]
            # Legacy, ambiguous or damaged source assets require a rebuild,
            # even if referenced from an older release rather than this one.
            source_ok = (len(sources) == 1 and isinstance(e.get("source_sha256"), str) and HEX.fullmatch(e["source_sha256"]) and
                         source_name in {f"{k[1]}--{k[0]}-source.tar.gz", f"source-{e.get('source_sha256')}.tar.gz"} and
                         release_asset_matches(sources[0], e.get("source_size"), e["source_sha256"]))
            if source_ok:
                e = dict(e, source_tag=source_tag)
            device_ok = profile in {"baseline", "optimized", "optimized-a57"} or (isinstance(e.get("device_proof_sha256"), str) and bool(HEX.fullmatch(e["device_proof_sha256"])))
            # An old oversized signed asset is unavailable to the current
            # Android installer. Keep its newest identity as a rebuild
            # requirement rather than falling back to an older release.
            installable = profile not in {"baseline", "optimized", "optimized-a57"} or e["size"] <= MAX_CORE_ZIP_BYTES
            records[k] = ({"tag": tag, "entry": e}
                          if installable and release_asset_matches(asset, e["size"], e["sha256"])
                          and source_ok and device_ok else None)
        if profile == "baseline" or desired <= records.keys():
            break
    return records, latest_keys


def index_matches_release(repo, profile, identity):
    # Matching-refs returns an empty list for an absent branch, unlike a
    # failed network/auth request. Never treat a transport error as absence.
    ref = "refs/heads/core-index-" + profile
    refs = json.loads(gh("api", f"repos/{repo}/git/matching-refs/heads/core-index-{profile}"))
    exact = [row for row in refs if row["ref"] == ref]
    if not exact:
        return False
    if len(exact) != 1:
        raise ValueError("Ambiguous core channel index ref")
    sha = exact[0]["object"]["sha"]
    if not re.fullmatch(r"[0-9a-f]{40}", sha):
        raise ValueError("Invalid core channel index ref")
    # The raw media type also supports index files above the Contents API's
    # 1 MiB base64-encoding threshold as the catalog grows.
    response = gh("api", "-H", "Accept: application/vnd.github.raw+json",
                  f"repos/{repo}/contents/index.json?ref={sha}")
    from core_channel_index import decode_index_envelope, strict_json, verified_payload, validate_publishable_manifest
    try:
        manifest, signature = decode_index_envelope(response)
        if digest(manifest) != identity["manifest_sha256"]:
            return False
        # The history lookup authenticated these exact manifest bytes. Both
        # signature-equivalence paths must still satisfy current app admission.
        parsed = strict_json(manifest)
        validate_publishable_manifest(parsed, profile)
        if parsed["tag"] != identity["tag"]:
            return False
        if digest(signature) == identity["signature_sha256"]:
            return True
        # The publisher preserves an already-authenticated ref when ECDSA
        # re-signing changes only the signature bytes. Recovery must use the
        # same equivalence relation, or every unchanged plan requests repair.
        verified, _, _ = verified_payload(response, profile, ROOT / "cores/signing-public.pem")
        return verified["tag"] == identity["tag"]
    except (ValueError, KeyError, TypeError, subprocess.CalledProcessError):
        return False


def plan_index_repair(repo, profile, result, identity):
    """Repair an interrupted index promotion without another build or release."""
    from core_channel_index import PROFILES as PUBLIC_PROFILES
    if result["publish"] or profile not in PUBLIC_PROFILES or not identity:
        return result
    if not index_matches_release(repo, profile, identity):
        if (result["matrix"]["include"] or len(result["reuse"]) != result["total"] or
                any(record["tag"] != identity["tag"] for record in result["reuse"])):
            raise ValueError("Index repair requires one complete unchanged signed release")
        return dict(result, publish=True, repair_index=dict(identity))
    return result


def prepare_index_repair(repo, profile, identity, reuse, destination, root=ROOT):
    """Revalidate the latest signed snapshot and assets before restoring its index."""
    from core_channel_index import PROFILES as PUBLIC_PROFILES
    if profile not in PUBLIC_PROFILES or not reuse:
        raise ValueError("Invalid index repair profile or empty snapshot")
    desired = {key(record["entry"]) for record in reuse}
    if len(desired) != len(reuse):
        raise ValueError("Duplicate index repair entry")
    current = {}
    records, latest = signed_history(repo, profile, desired, root, latest_identity=current)
    if (identity != current or latest != desired or len(records) != len(reuse) or
            any(records.get(key(record["entry"])) != record or record["tag"] != identity["tag"]
                for record in reuse)):
        raise ValueError("Signed release changed since index repair planning")
    # Verify exact binary bytes, including historical GitHub assets that do
    # not expose server digests, and validate referenced source packages.
    with tempfile.TemporaryDirectory(prefix="core-index-repair-") as temp:
        stage_reuse(repo, reuse, Path(temp), retain_binaries=False, verify_installable=True)
    from core_channel_index import MAX_INDEX_BYTES
    from core_release_snapshot import read_release_file, release_directory_identity, check_release_file_identity
    destination.mkdir(parents=True, exist_ok=True)
    directory = release_directory_identity(destination)
    gh("release", "download", identity["tag"], "--repo", repo, "--dir", str(destination),
       "--pattern", "manifest.json", "--pattern", "manifest.json.sig")
    release_directory_identity(destination, directory)
    observations = {}
    if (digest(read_release_file(destination / "manifest.json", MAX_INDEX_BYTES, observations.__setitem__)) != identity["manifest_sha256"] or
            digest(read_release_file(destination / "manifest.json.sig", MAX_INDEX_BYTES, observations.__setitem__)) != identity["signature_sha256"]):
        raise ValueError("Signed index payload changed since planning")
    for path, observed in observations.items():
        check_release_file_identity(path, observed)
    release_directory_identity(destination, directory)
    # The publisher independently verifies the signature again and enforces
    # the monotonic Git ref update. No asset or release is created here.


def select(matrix, records, latest_keys, profile, ndk, force=False, root=ROOT):
    desired = {key(j) for j in matrix["include"]}
    if len(desired) != len(matrix["include"]):
        raise ValueError("Duplicate planned core/ABI identity")
    build, reuse = [], []
    migrated = False
    complete_snapshot = profile in {"baseline", "optimized", "optimized-a57", "citra-arm64-jit", "yabause-arm64-jit"}
    for job in matrix["include"]:
        job = dict(job)
        fp = fingerprint(job, ndk, root)
        job["fingerprint"] = fp
        previous = records.get(key(job))
        entry = previous["entry"] if previous else {}
        matches = fp in (entry.get("fingerprint"), entry.get("incremental_fingerprint"))
        if not force and previous and not matches and profile in {"baseline", "optimized", "optimized-a57"} and not entry.get("incremental_fingerprint"):
            # A signed v2 fingerprint matching the *current* legacy recipe
            # proves the same inputs; preserve the original build fingerprint
            # and record the scoped v3 alias in the next signed snapshot.
            if entry.get("fingerprint") == fingerprint(job, ndk, root, legacy=True):
                previous = dict(previous, entry=dict(entry, incremental_fingerprint=fp))
                matches = migrated = True
        if not force and previous and matches:
            if complete_snapshot:
                reuse.append(previous)
        else:
            build.append(job)
    # Public snapshots retain the entire current catalog; partial legacy history
    # is consolidated even if all fingerprints can be reused without builds.
    changed = bool(build) or migrated or (complete_snapshot and latest_keys != desired)
    return {"matrix": {"include": build}, "reuse": reuse, "publish": changed,
            "total": len(desired), "rebuilt": len(build)}


def read_build_admission_inputs(matrix_text, matrix_file, proof_file):
    """Read bounded, unambiguous UTF-8 plan and proof inputs for release admission."""
    from core_matrix_shards import MAX_PLAN_FILE_BYTES, strict_plan_json
    from core_release_snapshot import MAX_RELEASE_EVIDENCE_BYTES, read_release_file, check_release_file_identity

    observed = {}
    def observe(path, identity):
        if observed.setdefault(path, identity) != identity:
            raise ValueError(f"Release admission input changed: {path.name}")

    if matrix_file is not None:
        raw = read_release_file(matrix_file, MAX_PLAN_FILE_BYTES, observe)
    else:
        raw = matrix_text.encode("utf-8")
        if len(raw) > MAX_PLAN_FILE_BYTES:
            raise ValueError("Core matrix exceeds size limit")
    matrix = strict_plan_json(raw)
    proof = strict_plan_json(read_release_file(proof_file, MAX_RELEASE_EVIDENCE_BYTES, observe))
    for path, identity in observed.items():
        check_release_file_identity(path, identity)
    return matrix, proof


def verify_build_artifacts(matrix, directory, ndk, nm=None, readelf=None, device_proof=None, require_source=False):
    """Match the exact downloaded bytes to the successful build's evidence."""
    import struct
    from core_build_policy import ELF_ABIS, REQUIRED_EXPORTS, ALLOWED_NEEDED, exports, dynamic_dependencies
    from check_elf_pages import stream_load_alignments, MIN_ALIGN
    from core_matrix_shards import matrix_jobs, strict_plan_json
    from core_release_snapshot import (MAX_CORE_BINARY_BYTES, MAX_RELEASE_EVIDENCE_BYTES,
        release_file, digest_release_stream, read_release_file, release_directory_identity,
        check_release_file_identity)

    jobs = matrix_jobs(matrix)
    if bool(nm) != bool(readelf):
        raise ValueError("Both independent ELF tools are required together")
    names, identities = set(), set()
    for job in jobs:
        if not isinstance(job, dict):
            raise ValueError("Invalid planned build job")
        core, abi, profile = (job.get(k) for k in ("core", "abi", "profile"))
        if (not isinstance(core, str) or not re.fullmatch(r"[a-z0-9_]{1,128}", core)
                or not isinstance(abi, str) or abi not in ELF_ABIS
                or not isinstance(profile, str) or not re.fullmatch(r"[a-z0-9-]{1,128}", profile)
                or (profile == "optimized-a57" and abi != "arm64-v8a")
                or not isinstance(job.get("commit"), str) or not re.fullmatch(r"[0-9a-f]{40}", job["commit"])
                or not isinstance(job.get("fingerprint"), str) or not HEX.fullmatch(job["fingerprint"])):
            raise ValueError("Unexpected planned artifact identity")
        artifact = ("core" if profile == "baseline" else "candidate-" + profile) + f"-{core}-{abi}"
        if len(artifact) > 255 or job.get("artifact") != artifact:
            raise ValueError("Unexpected planned artifact identity")
        if (core, abi) in identities or artifact in names:
            raise ValueError("Duplicate planned artifact")
        identities.add((core, abi))
        names.add(artifact)
    if device_proof is None:
        proofs = {}
    elif not isinstance(device_proof, dict):
        raise ValueError("Invalid device proof object")
    elif "profile" in device_proof:
        if len(jobs) != 1:
            raise ValueError("Single device proof requires one planned artifact")
        proofs = {jobs[0]["artifact"]: device_proof}
    else:
        proofs = device_proof
    if not proofs.keys() <= names or any(not isinstance(proof, dict) or not proof for proof in proofs.values()):
        raise ValueError("Unexpected or invalid device proof")
    for job in jobs:
        proof = proofs.get(job["artifact"])
        if require_source and job["profile"] in {"citra-arm64-jit", "yabause-arm64-jit"} and not proof:
            raise ValueError("Missing trusted device proof for JIT release")
        if proof and (any(proof.get(field) != job[field] for field in ("core", "abi", "profile"))
                or proof.get("release_fingerprint") != job["fingerprint"]
                or any(not isinstance(proof.get(field), str) or not HEX.fullmatch(proof[field])
                       for field in ("build_report_sha256", "binary_sha256"))):
            raise ValueError("Device proof does not bind planned artifact")
    if not jobs:
        return {}
    directory = Path(directory)
    root_identity = release_directory_identity(directory)
    folders, observed = {}, {}

    def observe(path, identity):
        if observed.setdefault(path, identity) != identity:
            raise ValueError(f"Staged build artifact changed: {path.name}")

    def check_folder(folder):
        release_directory_identity(directory, root_identity)
        release_directory_identity(folder, folders[folder])
        candidate = folder / "candidate.json"
        if candidate.exists() or candidate.is_symlink():
            raise ValueError("Unpublished GPU candidate cannot enter a core release")

    # Validate the entire directory inventory before hashing payloads.
    for job in jobs:
        folder = directory / job["artifact"]
        folders[folder] = release_directory_identity(folder)
        check_folder(folder)

    evidence = {}
    for job in jobs:
        core, abi = key(job)
        artifact = job["artifact"]
        folder = directory / artifact
        check_folder(folder)
        binary = folder / f"{core}_libretro_android.so"
        report_path = folder / "build.json"
        if not binary.is_file() or not report_path.is_file():
            raise ValueError(f"{core}/{abi}: missing binary or build report")
        report_bytes = read_release_file(report_path, MAX_RELEASE_EVIDENCE_BYTES, observe)
        report = strict_plan_json(report_bytes)
        if not isinstance(report, dict):
            raise ValueError("Build report must be a JSON object")
        expected = {field: job[field] for field in ("core", "abi", "commit", "profile", "fingerprint")}
        expected["ndk"] = ndk
        proof = proofs.get(artifact)
        if proof:
            if proof["build_report_sha256"] != digest(report_bytes):
                raise ValueError("Device proof does not bind original build report")
            expected.pop("fingerprint")
        if any(report.get(k) != val for k, val in expected.items()):
            raise ValueError(f"{core}/{abi}: build report recipe mismatch")
        size = report.get("binary_bytes")
        if (type(size) is not int or not 0 < size <= MAX_CORE_BINARY_BYTES
                or not isinstance(report.get("binary_sha256"), str) or not HEX.fullmatch(report["binary_sha256"])):
            raise ValueError(f"{core}/{abi}: invalid build report binary hash/size")
        with release_file(binary, size, observe) as (stream, actual_size):
            actual = digest_release_stream(stream, actual_size, binary.name)
            if report["binary_sha256"] != actual:
                raise ValueError(f"{core}/{abi}: build report binary hash/size mismatch")
            stream.seek(0)
            header = stream.read(64)
            machine, elfclass = ELF_ABIS[abi]
            if (len(header) < (64 if elfclass == 2 else 52)
                    or header[:7] != b"\x7fELF" + bytes((elfclass, 1, 1))
                    or struct.unpack_from("<HHI", header, 16) != (3, machine, 1)):
                raise ValueError(f"{core}/{abi}: ELF identity mismatch")
            aligns = stream_load_alignments(stream, binary)
            identity = {"elf_class": elfclass * 32, "elf_machine": machine}
            if (not aligns or any(a < MIN_ALIGN for a in aligns)
                    or any(type(report.get(k)) is not int or report[k] != val for k, val in identity.items())):
                raise ValueError(f"{core}/{abi}: ELF identity or alignment mismatch")
        needed = report.get("needed_libraries")
        if (type(report.get("export_count")) is not int or report["export_count"] < len(REQUIRED_EXPORTS)
                or type(report.get("linked_compile_commands")) is not int or report["linked_compile_commands"] < 1
                or report.get("unresolved_local_inputs") != []
                or not isinstance(needed, list) or any(not isinstance(lib, str) for lib in needed)
                or len(set(needed)) != len(needed) or not set(needed) <= ALLOWED_NEEDED):
            raise ValueError(f"{core}/{abi}: incomplete native verification evidence")
        if proof and proof.get("binary_sha256") != actual:
            raise ValueError("Device proof binary digest mismatch")
        if nm and readelf:
            # External tools reopen the path. Check the observed inode/size/time
            # around each invocation, not merely around the initial hash.
            check_folder(folder)
            check_release_file_identity(binary, observed[binary])
            symbols = exports(nm, binary)
            check_release_file_identity(binary, observed[binary])
            if not REQUIRED_EXPORTS <= symbols or len(symbols) != report["export_count"]:
                raise ValueError("Independent Libretro export verification failed")
            dependencies = dynamic_dependencies(readelf, binary)
            check_release_file_identity(binary, observed[binary])
            check_folder(folder)
            if dependencies != sorted(needed):
                raise ValueError("Independent ELF dependency verification failed")
        source_evidence = {}
        if require_source:
            source = folder / "source.tar.gz"
            size = report.get("source_size")
            source_hash = report.get("source_sha256")
            licenses = report.get("source_license_files")
            if (not source.is_file() or type(size) is not int or not 0 < size < 2 * 1024**3
                    or not isinstance(source_hash, str) or not HEX.fullmatch(source_hash)
                    or not isinstance(licenses, list) or not licenses
                    or any(not isinstance(name, str) or not name for name in licenses)):
                raise ValueError("Missing source distribution evidence")
            with release_file(source, size, observe) as (stream, actual_size):
                if digest_release_stream(stream, actual_size, source.name) != source_hash:
                    raise ValueError("Source package hash mismatch")
            source_evidence = {k: report[k] for k in ("source_sha256", "source_size")}
        evidence[artifact] = {"binary_sha256": actual, "build_report_sha256": digest(report_bytes),
                              "report_json": report_bytes.decode("utf-8"), **source_evidence,
                              "device_proof_sha256": digest(json.dumps(proof, sort_keys=True, separators=(",", ":"), allow_nan=False).encode()) if proof else None}

    # A later artifact or external tool must not invalidate earlier evidence.
    for folder in folders:
        check_folder(folder)
    for path, identity in observed.items():
        check_release_file_identity(path, identity)
    return evidence

REUSE_BATCH_SIZE = 16


def reuse_batches(groups, retain_binaries):
    # Index-only recovery needs no retained binary and must not require disk
    # space for the entire channel. One asset at a time bounds peak storage.
    limit = REUSE_BATCH_SIZE if retain_binaries else 1
    for tag, group in groups.items():
        for offset in range(0, len(group), limit):
            yield tag, group[offset:offset+limit]


def stage_reuse(repo, reuse, destination, retain_binaries=True, verify_installable=False):
    from core_release_snapshot import (MAX_CORE_ZIP_BYTES, installable_binary_digest, file_record,
                                       release_directory_identity, check_release_file_identity,
                                       unlink_verified_release_file)
    entries = []
    groups = {}
    seen = set()
    source_releases = {}
    checked_sources = set()

    def valid_size_hash(entry, size_key, hash_key):
        size, digest = entry.get(size_key), entry.get(hash_key)
        return (type(size) is int and size > 0 and isinstance(digest, str)
                and HEX.fullmatch(digest) is not None)

    # Validate the entire plan before touching the destination or downloading
    # anything. A bad later record must not leave a partial staged release.
    for record in reuse:
        entry = record["entry"]
        name = entry.get("asset")
        tag = record.get("tag")
        if (not isinstance(entry.get("core"), str)
                or not re.fullmatch(r"[a-z0-9_]+", entry["core"])
                or not isinstance(entry.get("abi"), str)
                or entry["abi"] not in {"arm64-v8a", "armeabi-v7a", "x86", "x86_64"}
                or not isinstance(tag, str)
                or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,159}", tag)
                or name != f"{entry['abi']}--{entry['core']}_libretro_android.so.zip"
                or Path(name).name != name or name in seen
                or not valid_size_hash(entry, "size", "sha256")
                or (verify_installable and entry["size"] > MAX_CORE_ZIP_BYTES)):
            raise ValueError("Invalid or duplicate reuse asset")
        if any(field in entry for field in ("source_asset", "source_tag", "source_sha256", "source_size")):
            source_name = entry.get("source_asset")
            source_tag = entry.get("source_tag", tag)
            if (not isinstance(source_tag, str)
                    or not re.fullmatch(r"[a-z0-9][a-z0-9-]{0,159}", source_tag)
                    or not valid_size_hash(entry, "source_size", "source_sha256")
                    or not isinstance(source_name, str)
                    or source_name not in {
                        f"{entry['abi']}--{entry['core']}-source.tar.gz",
                        f"source-{entry['source_sha256']}.tar.gz"}):
                raise ValueError("Invalid source reuse asset")
        seen.add(name)
        groups.setdefault(tag, []).append(entry)
    destination.mkdir(parents=True, exist_ok=True)
    directory = release_directory_identity(destination)
    observations = {}
    for tag, group in reuse_batches(groups, retain_binaries):
        release_directory_identity(destination, directory)
        patterns = [arg for entry in group for arg in ("--pattern", entry["asset"])]
        gh("release", "download", tag, "--repo", repo, "--dir", str(destination), *patterns)
        release_directory_identity(destination, directory)
        for entry in group:
            release_directory_identity(destination, directory)
            name = entry["asset"]
            target = destination / name
            if verify_installable:
                binary_digest = installable_binary_digest(target, entry["core"], entry["size"], entry["sha256"], observations.__setitem__)
                if entry.get("binary_sha256") is not None and binary_digest != entry["binary_sha256"]:
                    raise ValueError(f"Reused ZIP does not contain the verified binary: {name}")
            elif file_record(target, entry["size"], observations.__setitem__)["sha256"] != entry["sha256"]:
                raise ValueError(f"Reused asset failed signature-bound hash/size: {name}")
            if not retain_binaries:
                unlink_verified_release_file(target, observations.pop(target), directory)
            if "source_asset" in entry:
                source_name = entry["source_asset"]
                source_tag = entry.get("source_tag",tag)
                identity = (source_tag,source_name,entry["source_sha256"],entry["source_size"])
                if identity not in checked_sources:
                    if source_tag not in source_releases:
                        source_releases[source_tag] = json.loads(gh("api",f"repos/{repo}/releases/tags/{source_tag}"))
                    release = source_releases[source_tag]
                    assets = [a for a in release["assets"] if a["name"]==source_name]
                    if release["draft"] or len(assets)!=1 or assets[0]["size"]!=entry["source_size"]:
                        raise ValueError("Reused source package is unavailable")
                    expected = "sha256:"+entry["source_sha256"]
                    if assets[0].get("digest"):
                        if assets[0]["digest"]!=expected:
                            raise ValueError("Reused source package digest mismatch")
                    else:
                        # Old GitHub assets may lack a server digest. Verify once
                        # in a temporary directory, never re-upload or retain it.
                        with tempfile.TemporaryDirectory() as temp:
                            source_directory = release_directory_identity(temp)
                            gh("release","download",source_tag,"--repo",repo,"--dir",temp,"--pattern",source_name)
                            release_directory_identity(temp, source_directory)
                            source = Path(temp)/source_name
                            if file_record(source, entry["source_size"])["sha256"] != entry["source_sha256"]:
                                raise ValueError("Reused source package hash mismatch")
                    checked_sources.add(identity)
                entry = dict(entry,source_tag=source_tag)
            entries.append(entry)
    for path, observed in observations.items():
        check_release_file_identity(path, observed)
    release_directory_identity(destination, directory)
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="action", required=True)
    p = sub.add_parser("plan")
    for flag in ("repo", "profile", "ndk"):
        p.add_argument("--" + flag, required=True)
    p.add_argument("--force", action="store_true")
    matrix_input = p.add_mutually_exclusive_group(required=True)
    matrix_input.add_argument("--matrix")
    matrix_input.add_argument("--matrix-file", type=Path)
    p = sub.add_parser("cache-key")
    p.add_argument("--job", required=True)
    p.add_argument("--ndk", required=True)
    p.add_argument("--pgo-sha256", default="")
    p = sub.add_parser("assert-current")
    p.add_argument("--profile", required=True, choices=("baseline", "optimized", "optimized-a57", "citra-arm64-jit", "yabause-arm64-jit"))
    p.add_argument("--ndk", required=True)
    p.add_argument("--current-root", type=Path, required=True)
    p = sub.add_parser("verify-artifacts")
    matrix_input = p.add_mutually_exclusive_group(required=True)
    matrix_input.add_argument("--matrix")
    matrix_input.add_argument("--matrix-file", type=Path)
    p.add_argument("--directory", type=Path, required=True)
    p.add_argument("--ndk", required=True)
    p.add_argument("--nm", required=True)
    p.add_argument("--readelf", required=True)
    p.add_argument("--device-proof", type=Path, required=True)
    p = sub.add_parser("prepare-index-repair")
    for flag in ("repo", "profile"):
        p.add_argument("--" + flag, required=True)
    for flag in ("repair-file", "records-file", "destination"):
        p.add_argument("--" + flag, required=True, type=Path)
    p = sub.add_parser("reuse")
    p.add_argument("--repo", required=True)
    records_input = p.add_mutually_exclusive_group(required=True)
    records_input.add_argument("--records")
    records_input.add_argument("--records-file", type=Path)
    p.add_argument("--destination", type=Path, required=True)
    args = parser.parse_args()
    if args.action == "verify-artifacts":
        matrix, proof = read_build_admission_inputs(args.matrix, args.matrix_file, args.device_proof)
        print(json.dumps(verify_build_artifacts(matrix, args.directory, args.ndk,
                                               args.nm, args.readelf, proof, require_source=True),
                         separators=(",", ":"), sort_keys=True))
        return
    if args.action == "cache-key":
        job = json.loads(args.job)
        fp = fingerprint(job, args.ndk)
        if job["profile"] == "pgo-use":
            if not HEX.fullmatch(args.pgo_sha256):
                raise ValueError("PGO cache requires the exact profile digest")
            fp = digest((fp + ":" + args.pgo_sha256).encode())
        print(fp)
        return
    if args.action == "assert-current":
        assert_current_recipe(ROOT, args.current_root.resolve(), args.profile, args.ndk)
        print("Current profile build fingerprints and release trust rules match.")
        return
    if args.action == "prepare-index-repair":
        prepare_index_repair(args.repo, args.profile, json.loads(args.repair_file.read_text()),
                             json.loads(args.records_file.read_text()), args.destination)
        return
    if args.action == "plan":
        matrix = json.loads(args.matrix_file.read_text() if args.matrix_file else args.matrix)
        desired = {key(j) for j in matrix["include"]}
        identity = {}
        records, latest = ({}, None) if args.force else signed_history(
            args.repo, args.profile, desired, latest_identity=identity)
        result = select(matrix, records, latest, args.profile, args.ndk, args.force)
        result = plan_index_repair(args.repo, args.profile, result, identity)
    else:
        result = stage_reuse(args.repo, json.loads(args.records_file.read_text() if args.records_file else args.records), args.destination)
    print(json.dumps(result, separators=(",", ":")))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Core release: {error}")

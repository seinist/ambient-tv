"""Trace the selected ELF back to the compiler invocations that contributed to it."""
from collections import Counter
from pathlib import Path
import os
import re
import stat
from core_acceleration_audit import DRIVER, ASSEMBLER, SOURCE, assembler_source, build_commands, compile_source, DRIVER_VALUE_OPTIONS


def driver_options(args):
    """Yield driver-level options and operands, excluding forwarded operands."""
    tokens = iter(args)
    for token in tokens:
        if token == "--":
            break
        if token in DRIVER_VALUE_OPTIONS:
            operand = next(tokens, None)
            if operand is None:
                raise ValueError(f"Missing compiler argument for {token}")
            yield token, operand
        else:
            yield token, None


def single_driver_source(args):
    """Recognize one source operand even for a non-object compiler action."""
    sources = set()
    tokens = iter(args)
    literal = False
    for token in tokens:
        if not literal:
            if token == "--":
                literal = True
                continue
            if token in DRIVER_VALUE_OPTIONS:
                if next(tokens, None) is None:
                    return None
                continue
            if token.startswith("-"):
                continue
        if SOURCE.search(token):
            sources.add(token.replace("\\", "/"))
    return next(iter(sources)) if len(sources) == 1 else None


def declared_output(args):
    output = None
    flags = set()
    for token, operand in driver_options(args):
        flags.add(token)
        if token == "-o":
            output = operand
        elif token.startswith("-o") and len(token) > 2 and not token.startswith(
                ("-objcmt-", "-object-file-name=")):
            # Clang accepts joined -oFILE (including a literal leading '='
            # in FILE); longer recognized -objcmt/-object-file-name switches
            # are driver options in their own right.
            output = token[2:]
    if output is None:
        source = compile_source(args)
        if source is not None:
            # One compile input and no explicit output: Clang writes its
            # basename in the current directory, not beside the source.
            suffix = ".bc" if "-emit-llvm" in flags else ".o"
            output = Path(source).with_suffix(suffix).name
        elif "-S" in flags and not flags & {"-E", "-M", "-MM", "-fsyntax-only"}:
            source = single_driver_source(args)
            if source is not None:
                suffix = ".ll" if "-emit-llvm" in flags else ".s"
                output = Path(source).with_suffix(suffix).name
    return output


def dependency_output_option(args):
    """Explicit depfile destination, including stdout ('-')."""
    dep = None
    for token, operand in driver_options(args):
        if token == "-MF":
            dep = operand
        elif token.startswith("-MF") and len(token) > 3:
            dep = token[3:]
        elif token.startswith(("-Wp,-MD,", "-Wp,-MMD,")):
            parts = token.split(",")
            if len(parts) == 3 and parts[2]:
                dep = parts[2]
    return dep


def output_file(args, cwd):
    flags = {token for token, _ in driver_options(args)}
    if flags & {"-###", "--help", "--version", "-fsyntax-only"}:
        return None
    if flags & {"-M", "-MM"} and dependency_output_option(args) is not None:
        # In dependency-only mode -MF takes precedence over -o.
        return None
    output = declared_output(args)
    return (cwd / output).resolve() if output and output != "-" else None


# Linker options whose next token is metadata, not an input object.
LINK_VALUE_OPTIONS = {"-L", "-l", "--library-path", "--library", "-o", "-Map", "--Map",
                      "--exclude-libs", "--version-script", "-T", "--script", "-rpath",
                      "-rpath-link", "-soname", "--soname", "-u", "--undefined", "-m",
                      "--defsym", "--retain-symbols-file", "--dynamic-list",
                      # These files/values are not linked object code, even
                      # when their names end in .o, .obj or .a.
                      "--just-symbols", "-R", "-z", "--dependency-file",
                      "--out-implib", "--plugin", "-plugin", "--plugin-opt", "-plugin-opt",
                      "--symbol-ordering-file", "--export-dynamic-symbol-list",
                      "--wrap", "--trace-symbol", "-y", "--section-start"}


def linker_tokens(args):
    # The driver passes comma-separated -Wl arguments or individual
    # -Xlinker arguments. Keep their order for static/dynamic state changes.
    pieces = []
    i = 0
    while i < len(args):
        arg = args[i]
        i += 1
        if arg == "--":
            # Driver options stop here; preserve literal input paths, including
            # those beginning with a dash, without reinterpreting them as options.
            pieces.extend("./" + item if item.startswith("-") else item for item in args[i:])
            break
        if arg in DRIVER_VALUE_OPTIONS:
            if i == len(args):
                raise ValueError(f"Missing compiler argument for {arg}")
            operand = args[i]
            i += 1
            if arg == "-Xlinker":
                pieces.append(operand)
            elif arg in {"-L", "-l"}:
                pieces.extend((arg, operand))
            # Other driver-level operands (e.g. -include, -MT, -o) do not
            # contribute object files or linker search requests.
        elif arg.startswith("-Wl,"):
            pieces.extend(arg[4:].split(","))
        else:
            pieces.append(arg)
    return pieces


def inputs(args, cwd):
    result = set()
    pieces = iter(linker_tokens(args))
    for part in pieces:
        if part in LINK_VALUE_OPTIONS:
            next(pieces, None)
        elif not part.startswith("-") and Path(part).suffix in {".o", ".obj", ".a"}:
            result.add((cwd / part).resolve())
    return result


def library_inputs(args, cwd, archives, links):
    """Resolve explicit local -l searches without crediting a shadowed archive.

    Shared objects are audited separately by the ELF dependency check. This
    only traces static inputs in the explicit linker search directories.
    """
    directories = []
    requests = []
    static = any(token == "-static" for token, _ in driver_options(args))
    states = []
    tokens = iter(linker_tokens(args))
    for token in tokens:
        if token in {"-L", "--library-path", "-l", "--library"}:
            value = next(tokens, None)
            if value is None:
                raise ValueError(f"Missing linker argument for {token}")
            token = ("-L" if token in {"-L", "--library-path"} else "-l") + value
        elif token.startswith("--library-path="):
            token = "-L" + token.split("=", 1)[1]
        elif token.startswith("--library="):
            token = "-l" + token.split("=", 1)[1]
        elif token in LINK_VALUE_OPTIONS:
            next(tokens, None)
            continue
        if token.startswith("-L") and len(token) > 2:
            directories.append((cwd / token[2:]).resolve())
        elif token.startswith("-l") and len(token) > 2:
            requests.append((token[2:], static))
        elif token in {"-Bstatic", "-static", "-dn", "-non_shared"}:
            static = True
        elif token in {"-Bdynamic", "-dy", "-call_shared"}:
            static = False
        elif token == "--push-state":
            states.append(static)
        elif token == "--pop-state":
            if not states:
                raise ValueError("Unmatched linker --pop-state")
            static = states.pop()
    if states:
        raise ValueError("Unmatched linker --push-state")
    result = set()
    for name, static_only in requests:
        names = ([name[1:]] if name.startswith(":") else
                 [f"lib{name}.a"] if static_only else [f"lib{name}.so", f"lib{name}.a"])
        found = False
        for directory in directories:
            for filename in names:
                candidate = (directory / filename).resolve()
                if candidate in archives or candidate in links or candidate.is_file():
                    # Do not let a local shared library credit a different
                    # static archive with the same base name.
                    if Path(filename).suffix == ".a":
                        result.add(candidate)
                    found = True
                    break
            if found:
                break
    return result


def depfile_rule(content, file):
    """Parse the first compiler-generated Make rule, not shell syntax."""
    rule = content.replace("\\\n", " ").partition("\n")[0]
    words = []
    word = []
    target = True
    targets = []
    count_words = 0

    def append_word():
        nonlocal count_words
        if not word:
            return
        count_words += 1
        if count_words > DEPFILE_WORD_LIMIT or len(word) > DEPFILE_PATH_LIMIT:
            raise ValueError(f"Compiler dependency rule exceeds path budget: {file}")
        words.append("".join(word))
        word.clear()

    i = 0
    while i < len(rule):
        char = rule[i]
        i += 1
        if char == "\\":
            # GCC doubles existing backslashes before escaped whitespace,
            # but preserves backslashes before ordinary filename characters.
            count = 1
            while i < len(rule) and rule[i] == "\\":
                count += 1
                i += 1
            following = rule[i:i+1]
            if following and following in " \t\r":
                word.extend("\\" * (count // 2))
                if count % 2:
                    word.append(following)
                    i += 1
            elif following == "#" or (following == ":" and target):
                word.extend("\\" * (count - 1))
                word.append(following)
                i += 1
            else:
                word.extend("\\" * count)
        elif char == "$" and rule[i:i+1] == "$":
            word.append("$")
            i += 1
        elif char == ":" and target:
            append_word()
            targets = words
            words = []
            target = False
        elif char == "#":
            break
        elif char in " \t\r":
            append_word()
        else:
            word.append(char)
    if target or not targets:
        raise ValueError(f"Invalid compiler dependency rule: {file}")
    append_word()
    return targets, words


def depfile_prerequisites(content, file):
    return depfile_rule(content, file)[1]


def dependency_file(args, cwd):
    """Return the depfile written by this invocation, if known."""
    # -MF alone does not generate a depfile. Never credit an old .d from
    # a previous compilation that used different includes or flags.
    flags = {token for token, _ in driver_options(args)}
    if flags & {"-###", "--help", "--version"}:
        return None
    dep = dependency_output_option(args)
    if flags & {"-M", "-MM"}:
        # Dependency-only mode with -MF may overwrite a compile's depfile
        # without producing an object. Without -MF the output is stdout
        # or the explicit -o, which is tracked separately.
        return (cwd / dep).resolve() if dep is not None and dep != "-" else None
    generates_depfile = bool(flags & {"-MD", "-MMD"}) or any(
        token.startswith(("-Wp,-MD,", "-Wp,-MMD,")) and
        len(token.split(",")) == 3 and token.split(",")[2] for token in flags)
    if not generates_depfile:
        return None
    if dep is None:
        output = declared_output(args)
        if output is not None:
            # Even -o - writes the default depfile '-.d' (not stdout).
            dep = str(Path(output).with_suffix(".d"))
        elif (source := single_driver_source(args)) is not None:
            # Preprocessor/syntax actions may still write a default .d.
            dep = Path(source).with_suffix(".d").name
    return (cwd / dep).resolve() if dep is not None and dep != "-" else None


DEPFILE_BYTE_LIMIT = 16 * 1024 * 1024
DEPFILE_WORD_LIMIT = 250_000
DEPFILE_PATH_LIMIT = 4096


def read_depfile(file):
    # A generated Make rule can be large, but it is never an unbounded
    # input. Open nonblocking so an unexpected FIFO cannot hang the audit.
    fd = os.open(file, os.O_RDONLY | os.O_NONBLOCK)
    try:
        before = os.fstat(fd)
        if not stat.S_ISREG(before.st_mode) or before.st_size > DEPFILE_BYTE_LIMIT:
            raise ValueError(f"Invalid compiler dependency file size/type: {file}")
        chunks = bytearray()
        while len(chunks) <= before.st_size:
            chunk = os.read(fd, min(65536, before.st_size + 1 - len(chunks)))
            if not chunk:
                break
            chunks.extend(chunk)
        after = os.fstat(fd)
        if (len(chunks) != before.st_size
                or before.st_size != after.st_size
                or before.st_mtime_ns != after.st_mtime_ns
                or before.st_ctime_ns != after.st_ctime_ns):
            raise ValueError(f"Compiler dependency file changed during read: {file}")
    finally:
        os.close(fd)
    return chunks.decode("utf-8").replace("\r\n", "\n").replace("\r", "\n")


def custom_dependency_target(args):
    # -MT/-MQ may deliberately name a target other than the object.
    # Preserve that compiler feature; still require the primary source.
    for token, _ in driver_options(args):
        if token.startswith(("-MT", "-MQ")):
            return True
        if token.startswith("-Wp,") and any(
                part.startswith(("-MT", "-MQ")) for part in token[4:].split(",")):
            return True
    return False


def precompiled_header(args, cwd):
    """Recognize Clang's driver and CMake's forwarded cc1 PCH operands."""
    paths, forwarded = [], []
    for token, operand in driver_options(args):
        if token == "-include-pch":
            paths.append(operand)
        elif token == "-Xclang":
            forwarded.append(operand)
    tokens = iter(forwarded)
    for token in tokens:
        if token == "-include-pch":
            paths.append(next(tokens, None))
    if not paths:
        return None
    if len(paths) != 1 or not paths[0] or paths[0].startswith("-"):
        raise ValueError("Ambiguous precompiled header input")
    return (cwd / paths[0]).resolve()


def source_dependencies(args, cwd, *, pch_prefix=(), ordered=False):
    """Read the compiler-generated Make depfile for this exact linked object."""
    source = compile_source(args)
    primary = (cwd / source).resolve() if source else None
    found = [primary] if primary is not None else []
    file = dependency_file(args, cwd)
    if file is not None and file.exists():
        targets, prerequisites = depfile_rule(read_depfile(file), file)
        dependencies = [(cwd / value).resolve() for value in prerequisites]
        # Clang normally emits the translation unit first. When a PCH is
        # loaded it prepends the PCH producer's dependencies, starting with the
        # producer's own source. AST deserialization can reorder them, and
        # newer Clang (NDK 30) omits PCH inputs that did not affect it (e.g. a
        # libc++ header that is empty in this language mode). Require a
        # sub-multiset of the independently verified producer rule that starts
        # with its source, then the actual TU. Never accept a foreign or
        # duplicated entry, or mere membership of the source.
        index = 0
        if pch_prefix:
            index = dependencies.index(primary) if primary in dependencies else -1
        valid = primary is not None and index >= 0 and len(dependencies) > index and dependencies[index] == primary
        if valid and pch_prefix:
            head = dependencies[:index]
            valid = (primary not in pch_prefix and bool(head) and head[0] == pch_prefix[0]
                     and not (Counter(head) - Counter(pch_prefix)))
        if not valid:
            observed = [str(value) for value in dependencies[:max(index, 0) + 2]]
            raise ValueError(f"Compiler dependency rule does not name its primary source: {file} "
                             f"(primary={primary}, pch_prefix={len(pch_prefix)}, "
                             f"entries={len(dependencies)}, head={observed[:3]}, "
                             f"unexpected_in_prefix={[str(v) for v in (Counter(dependencies[:max(index, 0)]) - Counter(pch_prefix))][:5]})")
        output = output_file(args, cwd)
        if (output is not None and not custom_dependency_target(args)
                and output not in {(cwd / value).resolve() for value in targets}):
            raise ValueError(f"Compiler dependency rule does not name its object output: {file}")
        found = dependencies
    elif pch_prefix:
        raise ValueError(f"Missing dependency rule for precompiled header consumer: {file}")
    return found if ordered else set(found)


def update_archive(archives, objects, args, directory):
    """Record archive mutations, not read-only ar commands."""
    # MRI scripts can mutate archives without naming the output in argv.
    # No previously recorded membership can safely survive such a command.
    if "-M" in args:
        archives.clear()
        return
    # llvm-ar syntax: operation[modifiers] [relpos] [count] archive [files].
    # A relative member name can itself end in .a; it is not the archive.
    index = 0
    while index < len(args) and args[index].startswith("--"):
        option = args[index]
        index += 1
        if option in {"--help", "--version"}:
            return
        if option in {"--thin"} or option.startswith(
                ("--format=", "--plugin=", "--rsp-quoting=", "--output=")):
            continue
        if option in {"--format", "--plugin", "--rsp-quoting", "--output"} and index < len(args):
            index += 1
            continue
        archives.clear()  # Unknown option layout: do not guess the destination.
        return
    if index == len(args) or not re.fullmatch(r"-?[a-zA-Z]+", args[index]):
        archives.clear()
        return
    flags = args[index].lstrip("-")
    archive = index + 1 + bool(set(flags) & {"a", "b", "i"}) + ("N" in flags)
    if archive >= len(args) or args[archive].startswith("-"):
        archives.clear()
        return
    output = (directory / args[archive]).resolve()
    operations = [flag for flag in flags if flag in "dmpqrtx"]
    if not operations and "s" in flags:
        return  # Updating the symbol index does not establish membership.
    if len(operations) != 1:
        archives.pop(output, None)  # Unknown mutation: no stale evidence.
        return
    operation = operations[0]
    if operation in "mptx":
        return
    if "u" in flags or "L" in flags:
        # Timestamp-conditional replacement can retain the old object;
        # archive flattening does not preserve the nested archive identity.
        # Neither operation proves the new member set from argv alone.
        archives.pop(output, None)
        return
    members = archives.get(output, {})
    additions = inputs(args[archive + 1:], directory)
    if operation in "qr" and any(path.suffix == ".a" and path not in objects
                                  for path in additions):
        # A regular archive may contain a nested archive as opaque bytes;
        # thin/archive-flattening implementations may instead copy its members.
        # Neither is a proven direct object contribution to the outer archive.
        archives.pop(output, None)
        return
    if operation in "rd":
        # Regular ar replaces/deletes by member name. For ambiguous duplicate
        # names (including thin archives), omit all prior matching paths rather
        # than claim evidence from a member that may have been removed.
        names = {path.name for path in additions}
        members = {path: generation for path, generation in members.items() if path.name not in names}
    if operation in "qr":
        updated = members.copy()
        for path in additions:
            generation = objects.get(path, archives.get(path))
            if operation == "q" and path in updated and updated[path] is not generation:
                # Quick append retains the old member as well. A single path
                # cannot prove both object generations, so fail if linked.
                generation = object()
            updated[path] = generation
        archives[output] = updated
    elif operation == "d" and output in archives:
        archives[output] = members


def target_commands(log, cwd, root, library, required_sources=()):
    root = Path(root).resolve()
    library = Path(library).resolve()
    objects, archives, links = {}, {}, {}
    object_dirs = {}
    pch_edges = {}
    depfile_writers = {}
    snapshots = {}
    written_outputs = set()

    def forget_output(path):
        # A path has at most one known current producer. Invalidating every
        # kind of prior evidence also prevents a later archive or link from
        # inheriting an unrelated object at the same path.
        objects.pop(path, None)
        object_dirs.pop(path, None)
        pch_edges.pop(path, None)
        archives.pop(path, None)
        links.pop(path, None)
        snapshots.pop(path, None)
        depfile_writers.pop(path, None)

    for driver, args, directory in build_commands(log, cwd, root, strict=True, archive_events=True):
        if driver in {"archive-reset", "output-reset"}:
            for path in args:
                forget_output((directory / path).resolve())
        elif DRIVER.fullmatch(driver):
            flags = {token for token, _ in driver_options(args)}
            if flags & {"-###", "--help", "--version"}:
                continue  # These invocations do not write compiler outputs.
            depfile = dependency_file(args, directory)
            output = output_file(args, directory)
            if output is not None and output == depfile:
                raise ValueError(f"Compiler output aliases dependency file: {output}")
            if depfile is not None:
                # The filesystem contains the last writer's dependencies,
                # not the dependency file at the time of the selected link.
                forget_output(depfile)
                written_outputs.add(depfile)
                depfile_writers[depfile] = args
            if output is None:
                continue
            forget_output(output)
            written_outputs.add(output)
            if compile_source(args):
                pch = precompiled_header(args, directory)
                if pch is not None:
                    # Capture the generation actually visible at compilation,
                    # not a later PCH rebuilt before the selected link.
                    pch_edges[output] = (pch, objects.get(pch))
                objects[output] = args
                object_dirs[output] = directory
            elif "-shared" in flags and not flags & {
                    "-c", "-E", "-S", "-M", "-MM", "-fsyntax-only",
                    "--analyze", "-analyze", "-emit-ast", "-rewrite-objc", "-extract-api"}:
                links[output] = (args, directory)
                if output.name == library.name:
                    # Only snapshot candidate links. Archive member maps are
                    # replaced, never mutated, so later rebuilds cannot change this graph.
                    snapshots[output] = (objects.copy(), object_dirs.copy(),
                                         archives.copy(), links.copy(), pch_edges.copy())
        elif ASSEMBLER.fullmatch(driver):
            output = output_file(args, directory)
            source = assembler_source(args)
            if output is not None:
                forget_output(output)
                written_outputs.add(output)
                if source is not None:
                    objects[output] = ["-c", source, *args]
                    object_dirs[output] = directory
        else:
            update_archive(archives, objects, args, directory)
    candidates = [path for path in links if path == library]
    if not candidates and library not in written_outputs:
        # ndk-build links in obj/local and copies the result to libs/<abi>.
        # Do not silently substitute that fallback if the actual selected
        # path was explicitly written by a non-link command or invalidated.
        candidates = [path for path in links if path.name == library.name]
    if len(candidates) != 1:
        raise ValueError(f"Expected one link invocation for {library.name}; got {candidates}")
    target = candidates[0]
    link, directory = links[target]
    final_objects = objects
    objects, object_dirs, archives, links, pch_edges = snapshots[target]
    pending = list(inputs(link, directory))
    pending.extend(library_inputs(link, directory, archives, links))
    visited = set()
    unresolved = set()
    selected = []
    while pending:
        path = pending.pop()
        if path in visited:
            continue
        visited.add(path)
        if path in objects:
            selected.append(objects[path])
        elif path in archives:
            for member, generation in archives[path].items():
                if generation is not objects.get(member, archives.get(member)):
                    raise ValueError(f"Archive member changed after archiving: {member} in {path}")
                pending.append(member)
        elif path.is_relative_to(root):
            unresolved.add(str(path.relative_to(root)))
    if not selected:
        raise ValueError(f"No auditable compiled objects for {library.name}")
    # Each reachable object's dependency file is read once. The same snapshot
    # supplies both the source inventory and required patched-source evidence.
    dependencies = set()
    pch_prefixes = {}
    for obj in visited & objects.keys():
        if final_objects.get(obj) is not objects[obj]:
            raise ValueError(f"Linked object was recompiled after selected link: {obj}")
        depfile = dependency_file(objects[obj], object_dirs[obj])
        if (depfile is not None and depfile.is_file()
                and depfile_writers.get(depfile) is not objects[obj]):
            raise ValueError(f"Linked object's dependency file was overwritten: {depfile}")
        prefix = ()
        if obj in pch_edges:
            pch, generation = pch_edges[obj]
            if (generation is None or objects.get(pch) is not generation
                    or final_objects.get(pch) is not generation or pch in pch_edges):
                raise ValueError(f"Missing, changed or nested precompiled header producer: {pch}")
            if pch not in pch_prefixes:
                producer_dir = object_dirs[pch]
                producer_depfile = dependency_file(generation, producer_dir)
                if (producer_depfile is None or not producer_depfile.is_file()
                        or depfile_writers.get(producer_depfile) is not generation):
                    raise ValueError(f"Missing or changed precompiled header dependency rule: {pch}")
                pch_prefixes[pch] = tuple(source_dependencies(generation, producer_dir, ordered=True))
            prefix = pch_prefixes[pch]
        dependencies.update(source_dependencies(objects[obj], object_dirs[obj], pch_prefix=prefix))
    linked_sources = {str(dep.relative_to(root)) for dep in dependencies
                      if dep.is_relative_to(root)}
    required = {str(relative): (root / "src" / relative).resolve()
                for relative in required_sources}
    evidence = {relative: path in dependencies for relative, path in required.items()}
    if required:
        missing = [relative for relative, linked in evidence.items() if not linked]
        if missing:
            raise ValueError(f"Missing linked patched-source evidence: {missing}")
    return selected + [link], {
        "patched_source_evidence": evidence,
        "linked_output": str(target),
        "linked_compile_commands": len(selected),
        "linked_source_files": sorted(linked_sources),
        "linked_archives": len(visited & archives.keys()),
        "unresolved_local_inputs": sorted(unresolved),
        # Count against the whole log, not the link-time snapshot: compiles after
        # the selected link are still unrelated to it. Every selected object is
        # verified above to be the final producer of its path.
        "unrelated_compile_commands": len(final_objects) - len(selected),
    }

#!/usr/bin/env python3
"""Host SQL regression for the v13 membership-index migration (not Android)."""

import argparse
from pathlib import Path
import random
import re
import sqlite3


SOURCE = Path(__file__).resolve().parents[1] / (
    "app/src/main/java/com/ambient/tv/games/library/GameLibraryQueryIndex.kt"
)
TABLES = ("game_entries", "game_query", "game_query_metadata")
EXPECTED_INDEXES = {
    "game_entries_system", "game_entries_file", "game_entries_source_path",
    "sqlite_autoindex_game_entries_1",
}
SCHEMA = """
CREATE TABLE game_entries (
    folder_id TEXT NOT NULL, file_id TEXT NOT NULL, source_id TEXT NOT NULL,
    path TEXT NOT NULL, filename TEXT NOT NULL, system_id TEXT NOT NULL,
    internal_title TEXT, file_size INTEGER NOT NULL, modified INTEGER NOT NULL,
    favorite INTEGER NOT NULL DEFAULT 0, last_played INTEGER NOT NULL DEFAULT 0,
    seen INTEGER NOT NULL DEFAULT 0, manual_title TEXT, verified_title TEXT,
    dat_checked INTEGER NOT NULL DEFAULT 0, probe_version INTEGER NOT NULL DEFAULT 0,
    dat_version INTEGER NOT NULL DEFAULT -1, archive_crc TEXT, dat_crc TEXT,
    PRIMARY KEY(folder_id,file_id)
);
CREATE INDEX game_entries_system ON game_entries(system_id);
CREATE INDEX game_entries_source ON game_entries(source_id);
CREATE TABLE game_query(file_id TEXT PRIMARY KEY,stamp TEXT);
CREATE TABLE game_query_metadata(id INTEGER PRIMARY KEY,signature TEXT);
INSERT INTO game_query_metadata VALUES(1,'unchanged');
PRAGMA user_version=12;
"""


def migration_sql(source):
    text = source.read_text(encoding="utf-8")
    match = re.search(r"fun createEntryLookupIndexes\(db: SQLiteDatabase\) \{(.*?)\n    \}", text, re.S)
    if match is None:
        raise RuntimeError("Cannot locate production membership migration")
    statements = re.findall(r'db\.execSQL\("([^"\n]+)"\)', match.group(1))
    if len(statements) != 3:
        raise RuntimeError("Membership migration changed; update the host fixture audit")
    return statements


def indexes(db):
    return {row[1] for row in db.execute("PRAGMA index_list(game_entries)")}


def snapshot(db):
    return [db.execute(f"SELECT * FROM {table} ORDER BY rowid").fetchall() for table in TABLES]


def answers(db, params):
    result = []
    for fid, source, path in params:
        result.extend([
            db.execute("SELECT folder_id FROM game_entries WHERE file_id=? ORDER BY folder_id", (fid,)).fetchall(),
            db.execute("SELECT DISTINCT file_id FROM game_entries WHERE source_id=? AND path=? ORDER BY file_id",
                       (source, path)).fetchall(),
            db.execute("SELECT COUNT(*) FROM game_entries WHERE source_id=?", (source,)).fetchone(),
        ])
    return result


def run(source):
    ddl = migration_sql(source)
    checks = 0

    def check(actual, expected):
        nonlocal checks
        if actual != expected:
            raise AssertionError((actual, expected))
        checks += 1

    rng = random.Random(769)
    for case in range(200):
        db = sqlite3.connect(":memory:")
        try:
            db.executescript(SCHEMA)
            if case % 2:
                for sql in ddl[:2]:
                    db.execute(sql)
            initial_indexes = indexes(db)
            rows = []
            for i in range(rng.randrange(200)):
                fid = f"id{i}"
                src = rng.choice(["s1", "s2", "S1", "ä"])
                path = rng.choice(["Games/Ä", "Games/ä", "/%_", "Games/🕹️"]) + str(i)
                favorite = rng.randrange(2)
                for folder in rng.sample(["a", "b", "c", "d"], rng.randrange(1, 5)):
                    rows.append((folder, fid, src, path, path, "snes", None, 10, i, favorite, i))
                db.execute("INSERT INTO game_query VALUES(?,?)", (fid, path))
            db.executemany("""INSERT INTO game_entries(folder_id,file_id,source_id,path,filename,
                system_id,internal_title,file_size,modified,favorite,last_played) VALUES(?,?,?,?,?,?,?,?,?,?,?)""", rows)
            db.commit()
            original = snapshot(db)
            params = [(r[1], r[2], r[3]) for r in rows[::3]] + [("missing", "s1", "missing")]
            baseline = answers(db, params)
            for n in range(1, len(ddl) + 1):
                db.execute("BEGIN")
                for sql in ddl[:n]:
                    db.execute(sql)
                db.execute("PRAGMA user_version=13")
                db.rollback()
                check(db.execute("PRAGMA user_version").fetchone()[0], 12)
                check(indexes(db), initial_indexes)
                check(snapshot(db), original)
            db.execute("BEGIN")
            for sql in ddl:
                db.execute(sql)
            db.execute("PRAGMA user_version=13")
            db.commit()
            check(db.execute("PRAGMA user_version").fetchone()[0], 13)
            check(snapshot(db), original)
            check(indexes(db), EXPECTED_INDEXES)
            check(answers(db, params), baseline)
            # Repeated DDL must be harmless and all overlapping memberships remain editable.
            for sql in ddl:
                db.execute(sql)
            check(answers(db, params), baseline)
            for fid, _, _ in params:
                n = db.execute("UPDATE game_entries SET favorite=1 WHERE file_id=?", (fid,)).rowcount
                check(n, sum(r[1] == fid for r in rows))
                check(db.execute("SELECT COUNT(*) FROM game_entries WHERE file_id=? AND favorite=0",
                                 (fid,)).fetchone()[0], 0)
            check(db.execute("PRAGMA integrity_check").fetchone()[0], "ok")
        finally:
            db.close()
    print(f"PASS {checks} assertions / 200 fixtures / 600 rollback points; SQLite {sqlite3.sqlite_version}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, default=SOURCE, help="Production GameLibraryQueryIndex.kt")
    run(parser.parse_args().source)

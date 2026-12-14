"""Exercise bounded core-source HTTP and paired candidate staging."""
from email.message import Message
import http.client
import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

import core_update_download as download

REV = 'a' * 40
URL = f'https://raw.githubusercontent.com/owner/repo/{REV}/source.c'


class Response(io.BytesIO):
    def __init__(self, data, headers=(), status=200, url=URL):
        super().__init__(data)
        self.headers = Message()
        for name, value in headers:
            self.headers[name] = value
        self.status = status
        self.url = url
        self.requests = []

    def geturl(self):
        return self.url

    def read(self, size=-1):
        self.requests.append(size)
        return super().read(size)


class CoreSourceDownloadTest(unittest.TestCase):
    def fetch(self, response):
        opener = Mock()
        opener.open.return_value = response
        return download.fetch_core_source(URL, opener=opener)

    def test_exact_known_unknown_and_chunked_reads(self):
        for headers in ([], [('Content-Length', '7')], [('Transfer-Encoding', 'Chunked')],
                        [('Content-Encoding', 'Identity'), ('Content-Length', '7')]):
            with self.subTest(headers=headers), patch.object(download, 'MAX_SOURCE_FILE_BYTES', 7), patch.object(download, 'CHUNK', 3):
                response = Response(b'1234567', headers)
                self.assertEqual(self.fetch(response), b'1234567')
                self.assertEqual(response.requests, [3, 3, 2, 1])
                self.assertTrue(response.closed)

    def test_invalid_framing_is_rejected_without_read(self):
        cases = [([('Content-Length', '8')], 200, URL),
                 ([('Content-Length', '7'), ('Content-Length', '7')], 200, URL),
                 ([('Content-Length', '7, 7')], 200, URL),
                 ([('Content-Length', '-1')], 200, URL),
                 ([('Content-Length', '7'), ('Transfer-Encoding', 'chunked')], 200, URL),
                 ([('Transfer-Encoding', 'gzip')], 200, URL),
                 ([('Content-Encoding', 'gzip')], 200, URL),
                 ([('Content-Range', 'bytes 0-6/7')], 200, URL),
                 ([], 206, URL), ([], 302, URL), ([], 200, URL.replace(REV, 'b'*40))]
        for headers, status, url in cases:
            with self.subTest(headers=headers, status=status, url=url), patch.object(download, 'MAX_SOURCE_FILE_BYTES', 7):
                response = Response(b'1234567', headers, status, url)
                with self.assertRaises(ValueError):
                    self.fetch(response)
                self.assertEqual(response.requests, [])
                self.assertTrue(response.closed)

    def test_truncation_overflow_deadline_and_protocol_error(self):
        for data, headers in ((b'abc', [('Content-Length', '4')]), (b'abcde', [('Content-Length', '4')]), (b'abcde', [])):
            with self.subTest(data=data, headers=headers), patch.object(download, 'MAX_SOURCE_FILE_BYTES', 4):
                response = Response(data, headers)
                with self.assertRaises(ValueError):
                    self.fetch(response)
                self.assertTrue(response.closed)
                self.assertLessEqual(max(response.requests), 5)
        response = Response(b'abc')
        with patch.object(download.time, 'monotonic', side_effect=[0, 0, 91]):
            with self.assertRaisesRegex(ValueError, 'deadline'):
                self.fetch(response)
        self.assertTrue(response.closed)
        response = Response(b'abc')
        response.read = Mock(side_effect=http.client.IncompleteRead(b'ab', 3))
        with self.assertRaisesRegex(ValueError, 'HTTP response'):
            self.fetch(response)
        self.assertTrue(response.closed)

    def test_pinned_url_and_redirect_cleanup(self):
        for url in (URL.replace('https:', 'http:'), URL.replace('raw.githubusercontent.com', 'other.example'),
                    URL.replace(REV, 'main'), URL+'?x=1', URL+'#fragment', URL.replace('owner/repo', 'owner')):
            with self.subTest(url=url):
                opener = Mock()
                with self.assertRaises(ValueError):
                    download.fetch_core_source(url, opener=opener)
                opener.open.assert_not_called()
        response = io.BytesIO(b'redirect')
        with self.assertRaises(ValueError):
            download.NoSourceRedirect().redirect_request(None, response, 302, '', {}, URL)
        self.assertTrue(response.closed)

    def test_shared_budget_binds_wrapper_and_engine_without_overwriting(self):
        with tempfile.TemporaryDirectory() as temp, patch.object(download, 'MAX_SOURCE_TREE_BYTES', 6):
            root = Path(temp)
            fetch = Mock(return_value=b'abc')
            budget = download.SourceDownloadBudget()
            budget.stage(root/'wrapper', ['src/ü x.c'], 'owner/repo', REV, fetch)
            budget.stage(root/'engine', ['engine.c'], 'owner/engine', 'b'*40, fetch)
            self.assertEqual((root/'wrapper/src/ü x.c').read_bytes(), b'abc')
            self.assertEqual((root/'engine/engine.c').read_bytes(), b'abc')
            self.assertIn('src/%C3%BC%20x.c', fetch.call_args_list[0].args[0])
            self.assertEqual((budget.entries, budget.bytes), (2, 6))
            with self.assertRaisesRegex(ValueError, 'total byte budget'):
                budget.stage(root/'engine', ['more'], 'owner/engine', 'b'*40, fetch)
            self.assertEqual(fetch.call_count, 2)
            self.assertFalse((root/'engine/more').exists())

    def test_bad_paths_and_source_payloads_are_not_staged(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for path in ('../outside', '/absolute', 'src/../file', 'a//b', 'a/./b', '.git/config', 'a\\b', ''):
                with self.subTest(path=path):
                    fetch = Mock(return_value=b'abc')
                    with self.assertRaises(ValueError):
                        download.SourceDownloadBudget().stage(root, [path], 'owner/repo', REV, fetch)
                    fetch.assert_not_called()
            for data in (b'', b'  \n', 'not bytes', b'1234'):
                with self.subTest(data=data), patch.object(download, 'MAX_SOURCE_FILE_BYTES', 3):
                    with self.assertRaises(ValueError):
                        download.SourceDownloadBudget().stage(root, ['bad'], 'owner/repo', REV, lambda url: data)
                    self.assertFalse((root/'bad').exists())
            budget = download.SourceDownloadBudget()
            budget.stage(root, ['file'], 'owner/repo', REV, lambda url: b'original')
            with self.assertRaises(FileExistsError):
                budget.stage(root, ['file'], 'owner/repo', REV, lambda url: b'changed')
            self.assertEqual((root/'file').read_bytes(), b'original')
            with patch.object(download, 'MAX_SOURCE_ENTRIES', 1):
                fetch = Mock(return_value=b'abc')
                with self.assertRaisesRegex(ValueError, 'entry budget'):
                    budget.stage(root, ['more'], 'owner/repo', REV, fetch)
                fetch.assert_not_called()


    def test_entire_path_graph_checked_before_fetch_or_creation(self):
        for paths in (
                ["valid", "bad/../path"], ["same", "same"], ["a", "a/b"],
                ["a/b", "a"], ["good", "bad\0name"], ["good", "\ud800"],
                ["good", "a/" * 64 + "file"], ["good", "a" * 256]):
            with self.subTest(paths=repr(paths)), tempfile.TemporaryDirectory() as temp:
                root = Path(temp) / "new"
                fetch = Mock(return_value=b"source")
                with self.assertRaises(ValueError):
                    download.SourceDownloadBudget().stage(root, paths, "owner/repo", REV, fetch)
                fetch.assert_not_called()
                self.assertFalse(root.exists())
        with tempfile.TemporaryDirectory() as temp, patch.object(download, "MAX_SOURCE_ENTRIES", 3):
            root = Path(temp) / "new"
            fetch = Mock(return_value=b"source")
            with self.assertRaisesRegex(ValueError, "entry budget"):
                download.SourceDownloadBudget().stage(root, ["a/b/c/d"], "owner/repo", REV, fetch)
            fetch.assert_not_called()
            self.assertFalse(root.exists())

    def test_noncanonical_urls_rejected_before_open(self):
        base = URL.rsplit("/", 1)[0] + "/"
        for path in ("../source.c", "a//b", "%2e%2e/source.c", "a%2Fb",
                     "%00source.c", "%FF", "a%5Cb", "a%zz", ".git/config", "a b"):
            with self.subTest(path=path):
                opener = Mock()
                with self.assertRaises(ValueError):
                    download.fetch_core_source(base + path, opener=opener)
                opener.open.assert_not_called()
        for url in (" " + URL, URL + "#", URL + "?", URL.replace("source", "sou\nrce")):
            opener = Mock()
            with self.assertRaises(ValueError):
                download.fetch_core_source(url, opener=opener)
            opener.open.assert_not_called()
        self.assertEqual(download.source_url("owner/repo", REV, "src/ü x.c"),
                         base + "src/%C3%BC%20x.c")

    def test_existing_collision_and_symlink_are_rejected_before_fetch(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "root"
            outside = Path(temp) / "outside"
            root.mkdir()
            outside.mkdir()
            (outside / "keep").write_bytes(b"untouched")
            (root / "alias").symlink_to(outside, target_is_directory=True)
            (root / "existing").write_bytes(b"old")
            (root / "leaf").symlink_to(outside / "keep")
            for relative in ("alias/new", "existing", "existing/child", "leaf"):
                with self.subTest(relative=relative):
                    fetch = Mock(return_value=b"new")
                    with self.assertRaises(OSError):
                        download.SourceDownloadBudget().stage(root, ["good", relative], "owner/repo", REV, fetch)
                    fetch.assert_not_called()
                    self.assertFalse((root / "good").exists())
                    self.assertFalse((outside / "new").exists())
                    self.assertEqual((outside / "keep").read_bytes(), b"untouched")
            link = Path(temp) / "root-alias"
            link.symlink_to(outside, target_is_directory=True)
            fetch = Mock(return_value=b"new")
            with self.assertRaises(OSError):
                download.SourceDownloadBudget().stage(link, ["new"], "owner/repo", REV, fetch)
            fetch.assert_not_called()

    def test_parent_and_leaf_replacement_during_fetch(self):
        for mutation in ("root", "parent", "link", "leaf"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                base = Path(temp)
                root = base / "root"
                outside = base / "outside"
                outside.mkdir()
                def fetch(url):
                    if mutation == "root":
                        root.rename(base / "retired")
                        root.mkdir()
                    elif mutation in ("parent", "link"):
                        (root / "src").rename(root / "retired")
                        if mutation == "link":
                            (root / "src").symlink_to(outside, target_is_directory=True)
                        else:
                            (root / "src").mkdir()
                    else:
                        (root / "src/file").write_bytes(b"foreign")
                    return b"new"
                budget = download.SourceDownloadBudget()
                with self.assertRaises((ValueError, OSError)):
                    budget.stage(root, ["src/file"], "owner/repo", REV, fetch)
                self.assertEqual((budget.entries, budget.bytes), (0, 0))
                self.assertFalse((outside / "file").exists())
                self.assertFalse((base / "retired/src/file").exists())
                self.assertFalse((root / "retired/file").exists())
                if mutation == "leaf":
                    self.assertEqual((root / "src/file").read_bytes(), b"foreign")
                else:
                    self.assertFalse((root / "src/file").exists())


    def test_remaining_shared_budget_caps_production_http_read(self):
        opener = Mock()
        response = Response(b"1234", [("Content-Length", "4")])
        opener.open.return_value = response
        with self.assertRaisesRegex(ValueError, "download byte limit"):
            download.fetch_core_source(URL, opener=opener, max_bytes=3)
        self.assertEqual(response.requests, [])
        response = Response(b"1234")
        opener.open.return_value = response
        with self.assertRaisesRegex(ValueError, "allowed byte length"):
            download.fetch_core_source(URL, opener=opener, max_bytes=3)
        self.assertEqual(response.requests, [4])
        with tempfile.TemporaryDirectory() as temp, patch.object(download, "MAX_SOURCE_TREE_BYTES", 5):
            root = Path(temp)
            budget = download.SourceDownloadBudget()
            budget.stage(root, ["first"], "owner/repo", REV, lambda url: b"abc")
            fetch = Mock(return_value=b"de")
            with patch.object(download, "fetch_core_source", fetch):
                budget.stage(root, ["second"], "owner/repo", REV, fetch)
            self.assertEqual(fetch.call_args.kwargs, {"max_bytes": 2})
            self.assertEqual((budget.entries, budget.bytes), (2, 5))

    def test_later_fetch_cannot_silently_change_earlier_staged_file(self):
        import os
        for mutation in ("rewrite", "replace", "delete", "parent"):
            with self.subTest(mutation=mutation), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                first = root / "src/first"
                def fetch(url):
                    if url.endswith("/second"):
                        if mutation == "rewrite":
                            before = first.stat()
                            first.write_bytes(b"evil")
                            os.utime(first, ns=(before.st_atime_ns, before.st_mtime_ns))
                        elif mutation == "replace":
                            first.unlink()
                            first.write_bytes(b"good")
                        elif mutation == "delete":
                            first.unlink()
                        else:
                            first.parent.rename(root / "retired")
                            first.parent.mkdir()
                            first.write_bytes(b"good")
                    return b"good"
                with self.assertRaises((ValueError, OSError)):
                    download.SourceDownloadBudget().stage(
                        root, ["src/first", "second"], "owner/repo", REV, fetch)


if __name__ == '__main__':
    unittest.main()

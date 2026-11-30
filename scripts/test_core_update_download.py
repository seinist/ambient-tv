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


if __name__ == '__main__':
    unittest.main()

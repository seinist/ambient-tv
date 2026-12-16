# X (read-only media library)

Ambient TV can show videos, GIFs and photos from X as a media system ("X"). It is an
**unofficial client**: it reads the same GraphQL endpoints as x.com's own web
client, with the signed-in account's session cookies. X does not permit this; the
account used can be restricted or suspended. Settings shows that notice before any
sign-in step and recommends a second account.

## What it does

- Read-only. No code path posts, likes, follows, bookmarks or marks anything as seen.
- Subscriptions are local, like SmartTube's without a Google account: Subscribe on a post
  page, an account page or in the player only adds the account to the app's own list
  (backed up with the settings). The "Subscriptions" section and Home row search
  `(from:a OR from:b …) filter:media` (Latest), one request per 15 accounts and page.
- The player's OSD shows the account under the post text and an account button (opens its
  media), like SmartTube's channel line and button.
- Sections: Following (chronological; a `filter:follows filter:media` search when the
  timeline call is unknown), For you, Bookmarks, Likes, followed accounts and an
  account's media. Sections whose web call is not found are not offered.
- Cards are the media of posts; a repost is shown as the original post. Media marked
  sensitive only shows when the account's own X setting allows it.
- Videos and GIFs play in the shared player as direct-play streams (`x:<post>:<index>`
  keys, `XMediaRepository`): the highest-bitrate MP4, HLS otherwise. No progress is
  reported to X. The player's queue is the page the card came from and reads the page's
  next part when playback nears the end of the loaded cards.
- Photos open the photo viewer on the photos of their page (or post), like Monogram's.
- Home rows (Following, For you, Bookmarks, Likes) in the Home row editor; read again on
  refresh, account or row changes and otherwise at most every five minutes.
- Global search: the X source searches posts with media (`<query> filter:media`).

## Sign-in

- On x.com's own login page in a WebView (`XLoginActivity`). Ambient TV never sees the
  password; once x.com sets `auth_token`, the session is taken over.
- Alternatively, an `auth_token` copied from a signed-in browser. The CSRF token (`ct0`)
  and the account id come from x.com's answer, or `account/settings` when absent.
- The session is stored in the encrypted preferences only and is not part of backups;
  the X switch and the card selection travel with the portable settings extras.

## Request signing and operation ids

x.com rotates GraphQL operation ids and signs requests with an
`x-client-transaction-id`. Both are read from x.com itself (page, entry module and its
imports, the sign module), refreshed every six hours and when X answers 403/404, and
kept in memory. No third-party generator service is used. Missing feature flags that
X names in a 400 answer are added and the call retried once.

## Third-party code

`XTransactionId.kt` is a Kotlin port of the transaction-id algorithm, verified against
the reference implementation on recorded fixtures (`XTransactionIdTest`).

- XClientTransaction — Copyright (c) 2025 Sarabjit Dhiman — MIT License
- Squawker (Dart port) — Copyright 2024 j-fbriere — MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy of this
software and associated documentation files (the "Software"), to deal in the Software
without restriction, including without limitation the rights to use, copy, modify,
merge, publish, distribute, sublicense, and/or sell copies of the Software, and to
permit persons to whom the Software is furnished to do so, subject to the following
conditions:

The above copyright notice and this permission notice shall be included in all copies
or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED,
INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A
PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF
CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE
OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## Logo

The system mark (`system_x.xml`) is the X logo from X Corp.'s brand toolkit, used only to
identify the service, like the other providers' marks. X is a trademark of X Corp.;
Ambient TV is not affiliated with or endorsed by X Corp.

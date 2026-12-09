# Third-party notices

## MediaServiceCore / SmartTube HTTP behavior reference

Tuber's experimental Windows and Android YouTube clients adapt HTTP request behavior and parsing patterns from yuliskov/MediaServiceCore, pinned at commit `c1d202fc21bd97d800a5f92d058cd8f5fbbd65d8`. Android TV reuses the Android account transport.

Upstream repository: https://github.com/yuliskov/MediaServiceCore

Relevant reference files include `youtubeapi/src/main/java/com/liskovsoft/youtubeapi/app/AppApi.java`, `app/models/AppInfo.java`, `app/models/ClientData.java`, `auth/V2/AuthApi.java`, `auth/V2/AuthApiHelper.java`, `common/helpers/AppClient.kt`, `common/models/gen/CommonHelper.kt`, `browse/v2/BrowseApiHelper.kt`, `browse/v2/BrowseService2.kt`, `browse/v2/gen/BrowseHelper.kt`, `common/models/impl/mediagroup/MediaGroupImpl.kt` (ChannelListMediaGroup), `common/models/impl/mediaitem/MediaItemImpl.kt` (TabMediaItem), `next/v2/gen/WatchNextHelper.kt`, and `googlecommon/common/helpers/DefaultHeaders.kt`.

The experimental watch-start and watch-progress requests also reference `track/TrackingApi.java`, `track/TrackingService.java`, and the playback-tracking model in `videoinfo/models/VideoInfo.java` at the same pin. Subscription actions reference `next/v2/WatchNextApi.kt`, `next/v2/WatchNextService.kt`, `actions/ActionsApi.java`, and `actions/ActionsApiHelper.java`. Like and Watch Later actions also reference `next/v2/gen/WatchNextHelper.kt`, `playlist/PlaylistApi.java`, and `playlist/PlaylistApiHelper.java`. No upstream Android binaries or runtime dependencies are bundled. Public TV client credentials are discovered at runtime, not distributed as source constants. Google and YouTube do not endorse this proof of concept.

The upstream MIT license is retained below:

MIT License

Copyright (c) 2020-present yuliskov

Permission is hereby granted, free of charge, to any person obtaining
a copy of this software and associated documentation files (the
"Software"), to deal in the Software without restriction, including
without limitation the rights to use, copy, modify, merge, publish,
distribute, sublicense, and/or sell copies of the Software, and to
permit persons to whom the Software is furnished to do so, subject to
the following conditions:

The above copyright notice and this permission notice shall be
included in all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE
LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION
WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

## YoutubeExplode

Native public-video playback uses YoutubeExplode **6.6.3**, source tag commit `d8b1928bf32802c43532465f4d202d066ce77667`, from https://github.com/Tyrrrz/YoutubeExplode. This is an independent, unsupported YouTube interface, not a Google-approved playback API. It receives public video IDs and uses a separate transport; Tuber does not give it Google device-authorization tokens or browser cookies. The notice is included with Windows application files.

MIT License

Copyright (c) 2016-2026 Oleksii Holub

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.

## SponsorBlock

Tuber's optional segment skipping uses the [SponsorBlock API](https://wiki.sponsor.ajay.app/w/API_Docs). Segment data is contributed by the [SponsorBlock community](https://sponsor.ajay.app/) and licensed under [CC BY-NC-SA 4.0](https://creativecommons.org/licenses/by-nc-sa/4.0/). Tuber filters and interprets segment timings for playback; it does not bundle a copy of the database.

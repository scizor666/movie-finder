# Movie Finder

An Android app for finding something to watch, with your TMDB account as the place where your ratings and lists live.

- **Search** movies and series by genre, subgenre, country, year, US age rating, score, votes and streaming service. Require or exclude genres, subgenres and countries, and hide what you've already seen.
- **IMDb scores** for ranking and filtering, from IMDb's own non-commercial dataset, downloaded by your phone.
- **Where to watch**: which services have a title, with links into their apps.
- **Watchlist and Watched** tabs with the same filters, plus your own rating.
- **Rate** a title, or mark it as watched without a rating.

<p>
  <img src="docs/search.png" width="32%" alt="Search results for dark comedies, ranked by IMDb score">
  <img src="docs/filters.png" width="32%" alt="Filters with age rating, genres and your own rating">
  <img src="docs/movie.png" width="32%" alt="Movie page with ratings, trailer and where to watch">
</p>

Streaming listings and age ratings are for the US only.

## Set it up

You need Android 11 or newer and a free [TMDB](https://www.themoviedb.org) account.

1. In TMDB, open **Settings → API** and request a key for personal use.
2. Start the app, paste the **API Read Access Token** (the long one), and tap **Connect**.
3. Approve the app on the TMDB page that opens.

The app creates a private list called "Watched" on your account, or uses an existing one with that name, for titles you've seen but not rated. TMDB has no other place for those.

## Build it

You need JDK 17 or newer and the Android SDK (platform 37).

```
./gradlew assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

The release build is signed with your debug key, which is fine for your own phone. Use your own key if you distribute it.

`tools/build_tables.py` rebuilds the two bundled ID tables from Wikidata.

### Add-ons

The app saves ratings to TMDB. To send them somewhere else as well, implement `Addon` (see `Addon.kt`) in a separate folder and point `addon.dir` in `local.properties` to it. Check that the site you send to allows it.

## Privacy

There is no server, account or tracking of its own. Your TMDB token stays in the app's private storage and is only sent to TMDB. The app talks to TMDB (data, images, your lists), IMDb (the weekly score file) and Wikidata (links to other sites, by public item ID). **Disconnect** in Settings clears everything from the phone.

## Data and terms

The [MIT license](LICENSE) covers this project's code only, not the data, logos or posters it shows (also in the screenshots):

- **TMDB**: this application uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB. Non-commercial use only; see the [API terms](https://www.themoviedb.org/api-terms-of-use). The TMDB logo belongs to TMDB.
- **IMDb**: information courtesy of IMDb (https://www.imdb.com). Used with permission. Personal, non-commercial use only; see the [dataset terms](https://developer.imdb.com/non-commercial-datasets/).
- **JustWatch** provides the streaming listings, through TMDB.
- **Wikidata** provides the bundled ID tables and the links to other sites (CC0).

If you use or change this app, you need to follow those terms yourself. Movie Finder isn't affiliated with any of the sites or services it links to.

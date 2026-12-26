# ALJOUD+ on the CloudStream engine

- **Goal:** the JoudyTV Plus interface unchanged; CloudStream extensions run in the background; users add their own repo from Settings.
- **Approach chosen:** build on JoudyTV Plus, which already runs `.cs3` files. Rejected: moving the interface into the CloudStream app (large rewrite, same result).
- **Free content:** one list, "المحتوى المجاني الكامل". Built-in links only point to licensed or public-domain sources; the site scrapers were removed.
- **Settings card "المستودعات والإضافات":** lists the repos; each opens its extensions. They install by themselves; a deleted one stays deleted until reinstalled there. Users can add and delete their own links.
- **Limit:** extensions that need CloudStream's own screens are skipped.
- **App id:** `com.droubyyy.aljoudplus`, so it installs next to the older apps.

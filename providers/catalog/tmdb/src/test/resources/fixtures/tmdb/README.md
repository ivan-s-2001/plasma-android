# TMDB fixtures

Real TMDB API v3 responses (`language=ru-RU`), captured 2026-11-16 and shortened (fewer list
items/episodes; episode `crew`/`guest_stars` removed). Contain only public metadata; requests
were made with the owner's key, which appears nowhere in these files.

`tv-1396.json`: the `last_episode_to_air` / `next_episode_to_air` fields were added by hand on
2026-11-23 in the TMDB response shape (series finale S5E16, aired 2013-09-29; `still_path` left null).

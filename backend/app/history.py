"""Multi-season match history for the prediction engine.

Primary source: football-data.co.uk season CSVs (results + shots + corners +
cards + bookmaker odds, 20+ years). Fallbacks when that host is unreachable:
FixtureDownload (Süper Lig) and OpenLigaDB (German leagues) - results only.

Every match is normalised to a plain dict:
    {'date': datetime(UTC), 'home': str, 'away': str, 'hg': int, 'ag': int,
     'odds': {'H','D','A'} | None, 'odds_close': {...} | None,
     'ou25': {'over','under'} | None, 'stats': {...}, 'season': int}
"""
from __future__ import annotations

import csv
import io
import json
import os
import re
import time
import unicodedata
from datetime import datetime, timezone
from difflib import get_close_matches
from threading import Lock
from urllib.error import HTTPError, URLError
from urllib.request import Request, urlopen

UA = {'User-Agent': 'Mozilla/5.0 (PalaBetAI research)'}
FD_SEASON_URL = 'https://www.football-data.co.uk/mmz4281/{code}/{div}.csv'
FD_FIXTURES_URL = 'https://www.football-data.co.uk/fixtures.csv'
FIXTUREDOWNLOAD_URL = 'https://fixturedownload.com/feed/json/{slug}-{year}'
OPENLIGA_URL = 'https://api.openligadb.de/getmatchdata/{shortcut}/{year}'

# league code -> sources. 'fd' = football-data.co.uk division,
# 'fixturedownload' / 'openliga' = keyless results-only fallbacks.
LEAGUES = {
    'TR1':    {'name': 'Türkiye Süper Lig', 'fd': 'T1', 'fixturedownload': 'super-lig'},
    'BL1':    {'name': 'Bundesliga', 'fd': 'D1', 'openliga': 'bl1'},
    'BL2':    {'name': '2. Bundesliga', 'fd': 'D2', 'openliga': 'bl2'},
    'PL':     {'name': 'Premier League', 'fd': 'E0', 'fixturedownload': 'epl'},
    'PLFREE': {'name': 'Premier League', 'fd': 'E0', 'fixturedownload': 'epl'},
    'ELC':    {'name': 'Championship', 'fd': 'E1'},
    'PD':     {'name': 'La Liga', 'fd': 'SP1', 'fixturedownload': 'la-liga'},
    'LALIGA': {'name': 'La Liga', 'fd': 'SP1', 'fixturedownload': 'la-liga'},
    'SA':     {'name': 'Serie A', 'fd': 'I1', 'fixturedownload': 'serie-a'},
    'FL1':    {'name': 'Ligue 1', 'fd': 'F1', 'fixturedownload': 'ligue-1'},
    'DED':    {'name': 'Eredivisie', 'fd': 'N1'},
    'PPL':    {'name': 'Primeira Liga', 'fd': 'P1'},
    'BEL':    {'name': 'Belçika Pro Lig', 'fd': 'B1'},
    'GRE':    {'name': 'Yunanistan Süper Lig', 'fd': 'G1'},
    'SCO':    {'name': 'İskoçya Premiership', 'fd': 'SC0'},
}

DEFAULT_SEASONS = 4          # current season + 3 previous
_TTL_CURRENT = 3 * 3600      # current season changes; refresh every 3h
_CACHE: dict = {}
_LOCK = Lock()
CACHE_DIR = os.environ.get('PALA_CACHE_DIR', '')


class HistoryError(Exception):
    pass


# ---------------------------------------------------------------- helpers

def season_start_year(now: datetime | None = None) -> int:
    now = now or datetime.now(timezone.utc)
    return now.year if now.month >= 7 else now.year - 1


def team_key(name: str) -> str:
    s = unicodedata.normalize('NFKD', name or '').casefold().replace('ı', 'i')
    s = ''.join(c for c in s if not unicodedata.combining(c))
    s = re.sub(r'\b(fk|fc|sk|as|ac|afc|cf|sc|ss|jk|spor kulubu|kulubu|1907|1903|1905|1923|1967)\b', ' ', s)
    return re.sub(r'[^a-z0-9]', '', s)


ALIASES = {
    'istanbulbasaksehir': 'basaksehir', 'buyuksehyr': 'basaksehir', 'basaksehir': 'basaksehir',
    'caykurrizespor': 'rizespor', 'genclerbirligi': 'genclerbirligi', 'genclerbirligiankara': 'genclerbirligi',
    'karagumruk': 'karagumruk', 'fatihkaragumruk': 'karagumruk', 'adsdemirspor': 'adanademirspor',
    'yenimalatyaspor': 'malatyaspor', 'ankaragucu': 'ankaragucu', 'mkeankaragucu': 'ankaragucu',
    'erzurumbb': 'erzurumspor', 'buyuksehirbelediyeerzurumspor': 'erzurumspor', 'erzurumsporfk': 'erzurumspor',
    'amedsportiffaaliyetler': 'amedspor', 'corumbelediyespor': 'corum', 'corumfk': 'corum',
    'gaziantepbb': 'gaziantep', 'gazisehirgaziantep': 'gaziantep', 'hatayspor': 'hatayspor',
    'manchesterunited': 'manunited', 'manutd': 'manunited', 'manchestercity': 'mancity',
    'nottinghamforest': 'nottmforest', 'tottenhamhotspur': 'tottenham', 'spurs': 'tottenham',
    'wolverhamptonwanderers': 'wolves', 'wolverhampton': 'wolves', 'brightonhovealbion': 'brighton',
    'westhamunited': 'westham', 'newcastleunited': 'newcastle', 'leedsunited': 'leeds',
    'bayernmunchen': 'bayernmunich', 'bayern': 'bayernmunich', 'borussiadortmund': 'dortmund',
    'borussiamonchengladbach': 'mgladbach', 'monchengladbach': 'mgladbach',
    'bayerleverkusen': 'leverkusen', 'bayer04leverkusen': 'leverkusen', 'rbleipzig': 'leipzig', 'rasenballsportleipzig': 'leipzig',
    'eintrachtfrankfurt': 'einfrankfurt', 'vflwolfsburg': 'wolfsburg', 'scfreiburg': 'freiburg', 'freiburg': 'freiburg',
    'tsghoffenheim': 'hoffenheim', '1899hoffenheim': 'hoffenheim', 'tsg1899hoffenheim': 'hoffenheim',
    '1fsvmainz05': 'mainz', 'mainz05': 'mainz', '1fcunionberlin': 'unionberlin', '1fckoln': 'koln', 'fckoln': 'koln',
    'vfbstuttgart': 'stuttgart', 'vflbochum': 'bochum', 'svwerderbremen': 'werderbremen', 'werderbremen': 'werderbremen',
    'fcaugsburg': 'augsburg', 'fcstpauli': 'stpauli', '1fcheidenheim1846': 'heidenheim', '1fcheidenheim': 'heidenheim',
    'hamburgersv': 'hamburg', 'atleticomadrid': 'athmadrid', 'athleticclub': 'athbilbao', 'athleticbilbao': 'athbilbao',
    'realbetis': 'betis', 'realsociedad': 'sociedad', 'intermilan': 'inter', 'internazionale': 'inter',
    'acmilan': 'milan', 'parissaintgermain': 'parissg', 'psg': 'parissg',
}


def canonical(name: str) -> str:
    k = team_key(name)
    return ALIASES.get(k, k)


def resolve_team(name: str, known: list[str]) -> str | None:
    """Map a fixture-feed team name onto the history's team names."""
    if not known:
        return None
    if name in known:
        return name
    by_key = {canonical(k): k for k in known}
    c = canonical(name)
    if c in by_key:
        return by_key[c]
    for key, original in by_key.items():   # 'galatasaray' vs 'galatasaraysk'
        if len(c) >= 5 and len(key) >= 5 and (c.startswith(key) or key.startswith(c)):
            return original
    close = get_close_matches(c, list(by_key), n=1, cutoff=0.78)
    return by_key[close[0]] if close else None


def _fetch(url: str, timeout: int = 15) -> bytes:
    with urlopen(Request(url, headers=UA), timeout=timeout) as r:
        return r.read()


def _cached(key, ttl, loader):
    now = time.monotonic()
    with _LOCK:
        item = _CACHE.get(key)
        if item and (ttl is None or now - item[0] < ttl):
            return item[1]
    value = loader()
    with _LOCK:
        _CACHE[key] = (now, value)
    return value


def _disk_path(name: str) -> str | None:
    return os.path.join(CACHE_DIR, name) if CACHE_DIR else None


def _fetch_with_disk(url: str, disk_name: str, use_disk_first: bool) -> bytes:
    path = _disk_path(disk_name)
    if path and use_disk_first and os.path.exists(path):
        with open(path, 'rb') as f:
            return f.read()
    try:
        raw = _fetch(url)
    except Exception:
        if path and os.path.exists(path):          # stale copy beats nothing
            with open(path, 'rb') as f:
                return f.read()
        raise
    if path:
        os.makedirs(CACHE_DIR, exist_ok=True)
        with open(path, 'wb') as f:
            f.write(raw)
    return raw


# ----------------------------------------------------- football-data.co.uk

def _num(row, key):
    v = (row.get(key) or '').strip()
    try:
        x = float(v)
        return x if x > 0 else None
    except ValueError:
        return None


def _triple(row, prefixes):
    for p in prefixes:
        h, d, a = _num(row, p + 'H'), _num(row, p + 'D'), _num(row, p + 'A')
        if h and d and a and min(h, d, a) > 1.0:
            return {'H': h, 'D': d, 'A': a}
    return None


def _parse_fd_date(row):
    d = (row.get('Date') or '').strip()
    t = (row.get('Time') or '').strip() or '12:00'
    for fmt in ('%d/%m/%Y %H:%M', '%d/%m/%y %H:%M'):
        try:
            # football-data times are UK local; treat as UTC (±1h is irrelevant here)
            return datetime.strptime(f'{d} {t}', fmt).replace(tzinfo=timezone.utc)
        except ValueError:
            continue
    return None


def parse_football_data_csv(content, season: int | None = None, *, require_result=True):
    if isinstance(content, bytes):
        content = content.decode('utf-8-sig', errors='replace')
    rows = csv.DictReader(io.StringIO(content))
    out = []
    for row in rows:
        home, away = (row.get('HomeTeam') or '').strip(), (row.get('AwayTeam') or '').strip()
        date = _parse_fd_date(row)
        if not home or not away or not date:
            continue
        try:
            hg, ag = int(row.get('FTHG', '')), int(row.get('FTAG', ''))
        except ValueError:
            if require_result:
                continue
            hg = ag = None
        over, under = _num(row, 'PC>2.5') or _num(row, 'Avg>2.5') or _num(row, 'B365>2.5'), \
            _num(row, 'PC<2.5') or _num(row, 'Avg<2.5') or _num(row, 'B365<2.5')
        stats = {k: _num(row, k) for k in ('HS', 'AS', 'HST', 'AST', 'HC', 'AC', 'HY', 'AY', 'HR', 'AR')}
        out.append({
            'date': date, 'home': home, 'away': away, 'hg': hg, 'ag': ag,
            # pre-match market (average across bookmakers, else Bet365/Pinnacle)
            'odds': _triple(row, ('Avg', 'B365', 'PS', 'BbAv', 'WH')),
            # closing line, same bookmaker basket as the pre-match odds (fair CLV)
            'odds_close': _triple(row, ('AvgC', 'PSC', 'B365C')),
            'ou25': {'over': over, 'under': under} if over and under else None,
            'stats': {k: v for k, v in stats.items() if v is not None},
            'season': season, 'div': (row.get('Div') or '').strip(),
        })
    out.sort(key=lambda m: m['date'])
    return out


def fd_season_code(start_year: int) -> str:
    return f'{start_year % 100:02d}{(start_year + 1) % 100:02d}'


def load_football_data(div: str, seasons: list[int]):
    matches = []
    current = season_start_year()
    for y in seasons:
        name = f'fd_{div}_{y}.csv'
        url = FD_SEASON_URL.format(code=fd_season_code(y), div=div)
        raw = _cached(('fd', div, y), _TTL_CURRENT if y >= current else None,
                      lambda: _fetch_with_disk(url, name, use_disk_first=y < current))
        matches += parse_football_data_csv(raw, y)
    return sorted(matches, key=lambda m: m['date'])


def load_fd_upcoming(div: str):
    raw = _cached(('fd_fixtures',), 1800, lambda: _fetch_with_disk(FD_FIXTURES_URL, 'fd_fixtures.csv', False))
    return [m for m in parse_football_data_csv(raw, require_result=False) if m['div'] == div and m['hg'] is None]


# ------------------------------------------------------------- fallbacks

def _parse_fixturedownload(raw, season):
    rows = json.loads(raw)
    out = []
    for r in rows if isinstance(rows, list) else []:
        hg, ag = r.get('HomeTeamScore'), r.get('AwayTeamScore')
        if type(hg) is not int or type(ag) is not int:
            continue
        try:
            date = datetime.fromisoformat(str(r.get('DateUtc')).replace(' ', 'T').replace('Z', '+00:00'))
        except ValueError:
            continue
        if r.get('HomeTeam') and r.get('AwayTeam'):
            out.append({'date': date.astimezone(timezone.utc), 'home': r['HomeTeam'], 'away': r['AwayTeam'],
                        'hg': hg, 'ag': ag, 'odds': None, 'odds_close': None, 'ou25': None,
                        'stats': {}, 'season': season})
    return out


def _parse_openliga(raw, season):
    out = []
    for m in json.loads(raw):
        if not m.get('matchIsFinished'):
            continue
        res = [r for r in m.get('matchResults', []) if r.get('resultTypeID') == 2] or \
              [r for r in m.get('matchResults', []) if r.get('resultOrderID') == 1]
        if not res:
            continue
        when = m.get('matchDateTimeUTC') or ''
        try:
            date = datetime.fromisoformat(when.replace('Z', '+00:00'))
        except ValueError:
            continue
        out.append({'date': date if date.tzinfo else date.replace(tzinfo=timezone.utc),
                    'home': m['team1']['teamName'], 'away': m['team2']['teamName'],
                    'hg': res[-1]['pointsTeam1'], 'ag': res[-1]['pointsTeam2'],
                    'odds': None, 'odds_close': None, 'ou25': None, 'stats': {}, 'season': season})
    return out


def load_fallback(cfg: dict, seasons: list[int]):
    current = season_start_year()
    matches = []
    for y in seasons:
        ttl = _TTL_CURRENT if y >= current else None
        try:
            if 'fixturedownload' in cfg:
                url = FIXTUREDOWNLOAD_URL.format(slug=cfg['fixturedownload'], year=y)
                raw = _cached(('fxd', url), ttl, lambda: _fetch_with_disk(url, f"fxd_{cfg['fixturedownload']}_{y}.json", y < current))
                matches += _parse_fixturedownload(raw, y)
            elif 'openliga' in cfg:
                url = OPENLIGA_URL.format(shortcut=cfg['openliga'], year=y)
                raw = _cached(('olg', url), ttl, lambda: _fetch_with_disk(url, f"olg_{cfg['openliga']}_{y}.json", y < current))
                matches += _parse_openliga(raw, y)
        except (HTTPError, URLError, TimeoutError, ValueError, KeyError, TypeError, OSError):
            continue
    return sorted(matches, key=lambda m: m['date'])


# ---------------------------------------------------------------- public

def load_history(league: str, n_seasons: int = DEFAULT_SEASONS, *, now: datetime | None = None):
    """Return (matches, source_name). Raises HistoryError if nothing usable."""
    cfg = LEAGUES.get(league)
    if cfg is None:
        raise HistoryError(f'Unknown league {league}')
    first = season_start_year(now)
    seasons = list(range(first - n_seasons + 1, first + 1))
    if 'fd' in cfg:
        try:
            m = load_football_data(cfg['fd'], seasons)
            if len(m) >= 100:
                return m, 'football-data.co.uk (sonuçlar + bahis oranları)'
        except (HTTPError, URLError, TimeoutError, ValueError, OSError):
            pass
    m = load_fallback(cfg, seasons)
    if len(m) >= 100:
        src = 'FixtureDownload' if 'fixturedownload' in cfg else 'OpenLigaDB'
        return m, f'{src} (yalnızca sonuçlar, oran yok)'
    raise HistoryError('Geçmiş maç verisi alınamadı')

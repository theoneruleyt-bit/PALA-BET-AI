from fastapi import FastAPI, HTTPException
from functools import lru_cache
from time import monotonic
from threading import Lock
from pydantic import BaseModel, Field
from .model import predict, elo_expected, fair_odds
from .football_data import get_matches as get_football_data_matches, ProviderError
from .openligadb import get_matches as get_openliga_matches, get_raw_matches, OpenLigaError, LEAGUES, discover_turkish_leagues, dynamic_fixtures, get_dynamic_raw
from .analysis_v06 import normalize, estimate, backtest
from .markets import extra_markets
from .turkey import fixtures as turkey_fixtures, raw_matches as turkey_raw, TurkeyFeedError
from .event_stats import get_event_estimates
from datetime import datetime, timezone
from . import engine
from .history import LEAGUES as ENGINE_LEAGUES, HistoryError

FREE_LEAGUE_NAMES = {'BL1':'Bundesliga','BL2':'2. Bundesliga','BL3':'3. Liga','UCL':'Şampiyonlar Ligi','DFB':'Almanya Kupası','PLFREE':'Premier League (topluluk)','LALIGA':'La Liga (topluluk)','UEL':'Avrupa Ligi','WBL':'Kadınlar Bundesliga','NLA':'Uluslar Ligi A','RLN':'Regionalliga Nord','RLNO':'Regionalliga Nordost'}

app = FastAPI(title='PALA AI SCORE - Research API', version='3.2.0')

_RESEARCH_CACHE = {}
_RESEARCH_LOCK = Lock()
_RESEARCH_TTL = 600

def _cache_get(key):
    with _RESEARCH_LOCK:
        item = _RESEARCH_CACHE.get(key)
        if item and monotonic() - item[0] < _RESEARCH_TTL:
            return item[1]
    return None

def _cache_put(key, value):
    with _RESEARCH_LOCK:
        if len(_RESEARCH_CACHE) > 400:
            _RESEARCH_CACHE.clear()
        _RESEARCH_CACHE[key] = (monotonic(), value)
    return value


class MatchInput(BaseModel):
    home_xg: float = Field(ge=0.05, le=8)
    away_xg: float = Field(ge=0.05, le=8)
    home_elo: float = Field(ge=500, le=3000)
    away_elo: float = Field(ge=500, le=3000)

@app.get('/health')
def health():
    return {'status':'ok','version':'3.2.0','mode':'research','keyless_leagues':list(LEAGUES)}

@app.get('/leagues')
def leagues():
    return {'keyless':[{'code':'TR1','name':'Türkiye Süper Lig 2026/27','provider':'FixtureDownload'}]+[{'code':code,'name':name} for code,name in FREE_LEAGUE_NAMES.items()], 'turkish_discovery':[], 'optional_token':['PL','PD','SA','FL1'], 'note':'Public data coverage varies. Only current TR1 fixtures are curated; other leagues may be incomplete.'}

def _turkish_catalog():
    try: return discover_turkish_leagues()
    except OpenLigaError: return []

@app.post('/analyze')
def analyze(data: MatchInput):
    p = predict(data.home_xg, data.away_xg)
    return {'probabilities':p.__dict__, 'fair_odds_1x2':{'home':fair_odds(p.home),'draw':fair_odds(p.draw),'away':fair_odds(p.away)}, 'elo_home_strength':elo_expected(data.home_elo,data.away_elo), 'data_source':'user_supplied', 'disclaimer':'Research only. Input parameters are not verified match statistics. No guaranteed outcome.'}

@app.get('/fixtures/{competition}')
def fixtures(competition: str):
    try:
        if competition == 'TR1':
            return turkey_fixtures()
        if competition in LEAGUES:
            return get_openliga_matches(competition)
        if competition.startswith('TR:'):
            return dynamic_fixtures(competition)
        if competition in ('PL','PD','SA','FL1'):
            return get_football_data_matches(competition)
        raise HTTPException(status_code=400, detail='Unsupported competition')
    except (OpenLigaError, ProviderError, TurkeyFeedError) as exc:
        raise HTTPException(status_code=503, detail='Fixture provider unavailable or not configured') from exc


@app.get('/research/{competition}/{match_id}')
def research(competition: str, match_id: str):
    cached = _cache_get((competition, match_id))
    if cached is not None:
        return cached
    if competition != 'TR1' and competition not in LEAGUES and not competition.startswith('TR:'):
        raise HTTPException(status_code=400, detail='Research not available for this competition')
    try:
        raw = turkey_raw() if competition == 'TR1' else (get_dynamic_raw(competition) if competition.startswith('TR:') else get_raw_matches(competition))
    except (OpenLigaError, TurkeyFeedError) as exc:
        raise HTTPException(status_code=503, detail='Historical provider unavailable') from exc
    target = next((m for m in raw if str(m.get('matchID')) == match_id), None)
    if target is None:
        raise HTTPException(status_code=404, detail='Match not found')
    home = (target.get('team1') or {}).get('teamName')
    away = (target.get('team2') or {}).get('teamName')
    before = target.get('matchDateTimeUTC')
    if competition in ENGINE_LEAGUES and home and away:
        try:
            kickoff = datetime.fromisoformat(before.replace('Z', '+00:00')) if before else None
            if kickoff is not None and kickoff.tzinfo is None:
                kickoff = kickoff.replace(tzinfo=timezone.utc)
            analysis, markets, full = engine.research_payload(competition, home, away, kickoff)
            return _cache_put((competition, match_id), {
                'source': full['model']['data_source'], 'competition': competition, 'match_id': match_id,
                'status': 'estimated', 'analysis': analysis, 'markets': markets, 'value': full['value'],
                'model': full['model'], 'expected_goals': full['expected_goals'],
                'validation': {'status': 'available_on_demand', 'endpoint': f'/validation/{competition}'},
                'event_markets': get_event_estimates(home, away) if competition == 'TR1' else {'corners': {'status': 'unavailable'}, 'yellow_cards': {'status': 'unavailable'}, 'red_cards': {'status': 'unavailable'}, 'penalties': {'status': 'unavailable'}},
                'note': engine.DISCLAIMER})
        except (HistoryError, ValueError):
            pass   # fall back to the original single-season estimate below
    history = normalize(raw)
    result = estimate(history, home, away, before=before) if home and away and before else None
    return _cache_put((competition, match_id), {'source':'FixtureDownload 2026/27' if competition == 'TR1' else 'OpenLigaDB (community data)', 'competition':competition, 'match_id':match_id, 'status':'estimated' if result else 'insufficient_data', 'analysis':result, 'markets':extra_markets(result) if result else None, 'validation':{'status':'available_on_demand','note':'Full historical backtest excluded from interactive match request to reduce latency'}, 'event_markets':get_event_estimates(home, away) if competition == 'TR1' else {'corners':{'status':'unavailable'},'yellow_cards':{'status':'unavailable'},'red_cards':{'status':'unavailable'},'penalties':{'status':'unavailable'}}, 'note':'Research-only estimates; past match scores are not xG. Data may be incomplete.'})


@app.get('/validation/{competition}')
def validation(competition: str):
    """Expensive walk-forward validation is deliberately separate from match loading."""
    if competition in ENGINE_LEAGUES:
        try:
            return {'competition': competition, 'validation': engine.league_backtest(competition)}
        except (HistoryError, ValueError):
            pass
    if competition != 'TR1' and competition not in LEAGUES:
        raise HTTPException(status_code=400, detail='Unsupported competition')
    cached = _cache_get(('validation', competition))
    if cached is not None:
        return cached
    try:
        raw = turkey_raw() if competition == 'TR1' else get_raw_matches(competition)
    except (OpenLigaError, TurkeyFeedError) as exc:
        raise HTTPException(status_code=503, detail='Historical provider unavailable') from exc
    return _cache_put(('validation', competition), {'competition':competition,'validation':backtest(normalize(raw))})


# ------------------------------------------------------------------ v3 engine
@app.get('/v3/leagues')
def v3_leagues():
    return {'leagues': [{'code': k, 'name': v['name'], 'odds_source': 'fd' in v} for k, v in ENGINE_LEAGUES.items()
                        if k not in ('PLFREE', 'LALIGA')], 'method': engine.METHOD}


@app.get('/v3/upcoming/{league}')
def v3_upcoming(league: str, days: int = 10):
    if league not in ENGINE_LEAGUES:
        raise HTTPException(status_code=400, detail='Unsupported league')
    try:
        return engine.upcoming(league, days=max(1, min(days, 30)))
    except (HistoryError, ValueError) as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc


@app.get('/v3/predict/{league}')
def v3_predict(league: str, home: str, away: str, odds_home: float | None = None,
               odds_draw: float | None = None, odds_away: float | None = None):
    """Predict any pairing. Optionally pass your bookmaker's odds to get a value check."""
    if league not in ENGINE_LEAGUES:
        raise HTTPException(status_code=400, detail='Unsupported league')
    odds = None
    if odds_home and odds_draw and odds_away:
        if min(odds_home, odds_draw, odds_away) <= 1.0:
            raise HTTPException(status_code=422, detail='Odds must be greater than 1.0')
        odds = {'H': odds_home, 'D': odds_draw, 'A': odds_away}
    try:
        return engine.predict_match(league, home, away, odds=odds)
    except (HistoryError, ValueError) as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc


@app.get('/v3/ratings/{league}')
def v3_ratings(league: str):
    if league not in ENGINE_LEAGUES:
        raise HTTPException(status_code=400, detail='Unsupported league')
    try:
        model, _, source = engine.get_model(league)
    except (HistoryError, ValueError) as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc
    return {'league': league, 'data_source': source, 'teams': model.team_ratings(),
            'note': 'attack > 1 ortalamadan fazla gol atar; defence < 1 ortalamadan az gol yer.'}


@app.get('/v3/backtest/{league}')
def v3_backtest(league: str, seasons: int = 2, blend: float | None = None,
                shots_mix: float | None = None, min_edge: float = 0.05):
    """Walk-forward test. Optional overrides let you compare model settings."""
    if league not in ENGINE_LEAGUES:
        raise HTTPException(status_code=400, detail='Unsupported league')
    if (blend is not None and not 0 <= blend <= 1) or (shots_mix is not None and not 0 <= shots_mix <= 1)             or not 0 <= min_edge <= 0.5:
        raise HTTPException(status_code=422, detail='blend/shots_mix must be in [0,1], min_edge in [0,0.5]')
    try:
        return engine.league_backtest(league, seasons=max(1, min(seasons, 5)), blend=blend,
                                      shots_mix=shots_mix, min_edge=min_edge)
    except (HistoryError, ValueError) as exc:
        raise HTTPException(status_code=503, detail=str(exc)) from exc

import math
from datetime import datetime, timedelta, timezone

import numpy as np
import pytest
from fastapi.testclient import TestClient

from app import backtest, dixon_coles as dc, engine, history
from app.value import assess, implied_probabilities, pool

START = datetime(2023, 8, 1, tzinfo=timezone.utc)
STRENGTH = {'Strong': (0.45, -0.40), 'Good': (0.2, -0.15), 'Mid1': (0, 0), 'Mid2': (0, 0),
            'Weak': (-0.25, 0.2), 'Poor': (-0.4, 0.35)}


def synthetic(seasons=3, seed=1):
    rng = np.random.default_rng(seed)
    teams = list(STRENGTH)
    out, day = [], 0
    for s in range(seasons):
        for rnd in range(4):          # each pairing home & away twice per season
            for h in teams:
                for a in teams:
                    if h == a:
                        continue
                    lh = math.exp(0.15 + 0.25 + STRENGTH[h][0] + STRENGTH[a][1])
                    la = math.exp(0.15 + STRENGTH[a][0] + STRENGTH[h][1])
                    hg, ag = int(rng.poisson(lh)), int(rng.poisson(la))
                    hst, ast_ = int(rng.poisson(lh * 3.2)), int(rng.poisson(la * 3.2))
                    p = dc.markets_from_matrix(dc.score_matrix(lh, la))['1x2']
                    odds = {'H': round(0.95 / p['home'], 2), 'D': round(0.95 / p['draw'], 2), 'A': round(0.95 / p['away'], 2)}
                    out.append({'date': START + timedelta(days=day), 'home': h, 'away': a, 'hg': hg, 'ag': ag,
                                'odds': odds, 'odds_close': odds, 'ou25': None, 'stats': {'HST': hst, 'AST': ast_}, 'season': 2023 + s})
                    day += 1
    return out


def test_fit_recovers_team_order_and_home_advantage():
    m = synthetic()
    model = dc.fit(m, m[-1]['date'] + timedelta(days=1), half_life=10000, ridge=0.5)
    att = dict(zip(model.teams, model.attack))
    assert att['Strong'] > att['Mid1'] > att['Poor']
    lh, la = model.rates('Strong', 'Poor')
    assert lh > 2 * la
    assert 0.1 < model.home_adv < 0.4


def test_fit_ignores_future_matches():
    m = synthetic()
    cut = m[200]['date']
    a = dc.fit(m, cut)
    b = dc.fit(m[:200], cut)
    assert a.n_matches == b.n_matches == 200
    assert np.allclose(a.attack, b.attack, atol=1e-6)


def test_score_matrix_and_markets_are_consistent():
    mx = dc.score_matrix(1.6, 1.1, -0.08)
    assert abs(mx.sum() - 1) < 1e-9
    mk = dc.markets_from_matrix(mx)
    assert abs(sum(mk['1x2'].values()) - 1) < 1e-3
    assert abs(mk['goal_lines']['2.5']['over'] + mk['goal_lines']['2.5']['under'] - 1) < 1e-3
    assert mk['double_chance']['1X'] == pytest.approx(mk['1x2']['home'] + mk['1x2']['draw'], abs=1e-3)
    # negative rho raises the draw probability relative to independent Poisson
    assert mk['1x2']['draw'] > dc.markets_from_matrix(dc.score_matrix(1.6, 1.1, 0))['1x2']['draw']


def test_value_assessment():
    probs = {'home': 0.55, 'draw': 0.25, 'away': 0.20}
    res = assess(probs, {'H': 2.10, 'D': 3.6, 'A': 4.0})
    assert res['recommendation']['outcome'] == '1'
    assert 0 < res['recommendation']['stake_pct'] <= 2.0
    none = assess(probs, {'H': 1.70, 'D': 3.6, 'A': 4.5})
    assert none['recommendation'] is None
    assert assess(probs, None)['status'] == 'no_odds'
    assert sum(implied_probabilities({'H': 2, 'D': 3.4, 'A': 3.8})) == pytest.approx(1)


def test_backtest_beats_baseline_on_synthetic_data():
    m = synthetic()
    r = backtest.run(m, test_from=START + timedelta(days=150), refit_days=30)
    assert r['evaluated_matches'] > 100
    assert r['model']['log_loss'] < r['baseline_frequencies']['log_loss']
    assert 'market_comparison' in r and 'value_betting' in r


CSV = """Div,Date,Time,HomeTeam,AwayTeam,FTHG,FTAG,FTR,HS,AS,HC,AC,B365H,B365D,B365A,AvgH,AvgD,AvgA,PSCH,PSCD,PSCA,Avg>2.5,Avg<2.5
T1,09/08/2025,19:00,Galatasaray,Gaziantep,3,0,H,18,6,7,2,1.20,7.0,13.0,1.22,6.8,12.5,1.18,7.5,15.0,1.6,2.3
T1,10/08/2025,19:00,Rizespor,Fenerbahce,,,,,,,,3.9,3.6,1.9,4.0,3.7,1.85,,,,1.8,2.0
"""


def test_parse_football_data_csv():
    rows = history.parse_football_data_csv(CSV.encode(), 2025)
    assert len(rows) == 1
    r = rows[0]
    assert (r['hg'], r['ag']) == (3, 0) and r['odds'] == {'H': 1.22, 'D': 6.8, 'A': 12.5}
    assert r['odds_close']['A'] == 15.0 and r['ou25']['over'] == 1.6 and r['stats']['HC'] == 7
    upcoming = [x for x in history.parse_football_data_csv(CSV, require_result=False) if x['hg'] is None]
    assert upcoming[0]['home'] == 'Rizespor' and upcoming[0]['odds']['A'] == 1.85


def test_team_resolution():
    known = ['Galatasaray', 'Basaksehir', 'Genclerbirligi', 'Fenerbahce', 'Karagumruk']
    assert history.resolve_team('Galatasaray SK', known) == 'Galatasaray'
    assert history.resolve_team('İstanbul Başakşehir', known) == 'Basaksehir'
    assert history.resolve_team('Gençlerbirliği', known) == 'Genclerbirligi'
    assert history.resolve_team('Fenerbahçe', known) == 'Fenerbahce'
    assert history.resolve_team('Unknown Town', known) is None


def test_fd_season_code():
    assert history.fd_season_code(2026) == '2627'
    assert history.fd_season_code(1999) == '9900'


def test_v3_endpoints_offline(monkeypatch):
    m = synthetic()
    monkeypatch.setattr(engine, 'load_history', lambda league, n_seasons=4: (m, 'synthetic'))
    monkeypatch.setattr(engine, 'load_fd_upcoming', lambda div: [])
    engine._models.clear(); engine._backtests.clear()
    monkeypatch.setattr(engine, '_validating', {'TR1'})   # no background validation thread in tests
    from app.main import app
    c = TestClient(app)
    r = c.get('/v3/predict/TR1', params={'home': 'Strong', 'away': 'Poor', 'odds_home': 1.5, 'odds_draw': 4.5, 'odds_away': 7})
    assert r.status_code == 200
    body = r.json()
    assert body['probabilities']['home'] > 0.6
    assert body['value']['status'] == 'ok'
    assert len(body['h2h']) == 6 and {body['h2h'][0]['home'], body['h2h'][0]['away']} == {'Strong', 'Poor'}
    assert c.get('/v3/ratings/TR1').json()['teams'][0]['team'] == 'Strong'
    assert c.get('/v3/predict/XX', params={'home': 'a', 'away': 'b'}).status_code == 400
    assert c.get('/v3/predict/TR1', params={'home': 'a', 'away': 'b', 'odds_home': 1, 'odds_draw': 3, 'odds_away': 3}).status_code == 422
    engine._models.clear()


def test_gate_disables_recommendations():
    probs = {'home': 0.55, 'draw': 0.25, 'away': 0.20}
    res = assess(probs, {'H': 2.10, 'D': 3.6, 'A': 4.0}, enabled=False, gate_reason='kapalı')
    assert res['recommendation'] is None and res['recommendations_enabled'] is False
    assert not any(r['value'] for r in res['outcomes']) and res['message'] == 'kapalı'


def test_pool_moves_toward_market():
    model, market = (0.6, 0.25, 0.15), (0.45, 0.30, 0.25)
    assert pool(model, market, 1.0) == model
    half = pool(model, market, 0.5)
    assert abs(sum(half) - 1) < 1e-9 and market[0] < half[0] < model[0]
    assert pool(model, market, 0.0) == pytest.approx(market)


def test_shots_mix_fit_runs_and_keeps_order():
    m = synthetic()
    model = dc.fit(m, m[-1]['date'] + timedelta(days=1), shots_mix=0.5)
    att = dict(zip(model.teams, model.attack))
    assert att['Strong'] > att['Mid1'] > att['Poor']


def test_backtest_blend_and_gate():
    m = synthetic()
    r = backtest.run(m, test_from=START + timedelta(days=150), refit_days=30, blend=0.5, shots_mix=0.3)
    assert r['config'] == {'blend': 0.5, 'shots_mix': 0.3, 'half_life': dc.HALF_LIFE_DAYS, 'min_edge': 0.05}
    assert 'blended' in r['market_comparison']
    assert backtest.passes_gate({'value_betting': {'bets': 100, 'roi': 0.03, 'closing_line_value': 0.01}})
    assert not backtest.passes_gate({'value_betting': {'bets': 100, 'roi': 0.03, 'closing_line_value': -0.01}})
    assert not backtest.passes_gate({'value_betting': {'bets': 20, 'roi': 0.3, 'closing_line_value': 0.05}})
    assert not backtest.passes_gate(None)


def test_engine_gate_uses_cached_backtest(monkeypatch):
    monkeypatch.setattr(engine, '_validating', set())
    engine._backtests.clear()
    started = []
    monkeypatch.setattr(engine, 'Thread', lambda target, daemon: type('T', (), {'start': lambda self: started.append(1)})())
    ok, reason = engine.recommendation_gate('BL1')
    assert not ok and 'doğrulanıyor' in reason and started == [1]
    engine._backtests[engine._production_key('BL1')] = (engine.time.monotonic(), {'value_betting': {'bets': 90, 'roi': 0.04, 'closing_line_value': 0.02}})
    assert engine.recommendation_gate('BL1') == (True, '')
    engine._backtests[engine._production_key('BL1')] = (engine.time.monotonic(), {'value_betting': {'bets': 90, 'roi': -0.1, 'closing_line_value': -0.02}})
    ok, reason = engine.recommendation_gate('BL1')
    assert not ok and 'yenemedi' in reason
    engine._backtests.clear()


def test_upcoming_uses_feed_names_and_attaches_odds(monkeypatch):
    m = synthetic()
    now = datetime.now(timezone.utc)
    monkeypatch.setattr(engine, 'load_history', lambda league, n_seasons=4: (m, 'synthetic'))
    monkeypatch.setattr(engine, '_validating', {'TR1'})
    monkeypatch.setattr(engine, '_fallback_fixtures', lambda league: [
        ('Strong FC', 'Poor SK', now + timedelta(days=1)), ('Good', 'Weak', now + timedelta(days=6))])
    monkeypatch.setattr(engine, 'load_fd_upcoming', lambda div: [
        {'home': 'Strong', 'away': 'Poor', 'date': now + timedelta(days=1, hours=1), 'odds': {'H': 1.5, 'D': 4.2, 'A': 7.0}}])
    engine._models.clear(); engine._backtests.clear()
    res = engine.upcoming('TR1')
    assert [x['home'] for x in res['matches']] == ['Strong FC', 'Good']      # feed display names, both days
    assert res['matches'][0]['value']['status'] == 'ok'                     # odds attached by name
    assert res['matches'][1]['value']['status'] == 'no_odds'
    assert res['matches'][1]['probabilities']['home'] > 0
    engine._models.clear()

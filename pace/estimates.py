"""Atribuição local, não faturamento. Só ledger é aditivo; hooks são cobertura.

Reconstrução cronológica dos últimos 90 dias, sem estado aprendido externo.
Blocos disjuntos (início, fim] de ~1 h; escala positiva sem intercepto, sem
ratear o medidor. Mínimo de 6 blocos ativos/6 pp para treino e 3 previsões
seguintes/2 pp para validação. Reavalia a cada bloco, inclusive erros por uso
sem lastro. É validação retrospectiva: correções tardias podem mudar o histórico.
Tarifas Standard de 18/12/2026 por milhão, só pesos relativos. Desconto 6.3,
contexto curto e fase do arredondamento são hipóteses, não regras da cota.
"""
from bisect import bisect_left
from collections import deque
from dataclasses import dataclass, field
from math import fsum


# Entrada já sem cache, leitura, saída (inclui raciocínio).
_RATES = {
    'gpt-6.3-astra': (8, .4, 40), 'gpt-6.2-astra': (8, .4, 40),
    'gpt-6-astra': (10, 1, 50), 'gpt-6.2-sol': (2, .1, 10),
    'gpt-6.1-sol': (2, .1, 10), 'gpt-6-sol': (2, .2, 10),
    'gpt-6.1-terra': (1, .05, 5), 'gpt-6-luna': (.1, .01, .5),
    'gpt-5.6-sol': (5, .5, 30), 'gpt-5.6-luna': (.2, .02, 1.2),
    'gpt-5.6-terra': (2, .2, 12), 'gpt-5.5': (5, .5, 30),
}
_GAP = 900


def _cost(model, inp, rd, outp, wr):
    # Sem TTL da escrita não há peso único defensável.
    if not isinstance(model, str) or wr != 0 or any(type(n) is not int or n < 0 for n in (inp, rd, outp)):
        return None
    name = model.removeprefix('openai/').removesuffix('-900k')
    if name not in _RATES:
        return None
    i, r, o = _RATES[name]
    return (inp*i + rd*r + outp*o) / (3e6 if name == 'gpt-6.3-astra' else 1e6)


@dataclass
class _Block:
    left: int
    base: float
    right: int
    used: float
    change: int
    segment: int
    closed: bool = False
    conflict: bool = False
    rows: list = field(default_factory=list)


def _windows(c, low, stamp):
    blocks = []
    block = previous = None
    segment = 0
    import telemetry
    for t, u, r in telemetry.weekly(c,low,stamp):
        if not (type(t) is int and isinstance(u, (float, int)) and 0 <= u < 100
                and type(r) is int and t < r <= t+8*86400):
            block = previous = None
            continue
        if previous and t-previous[0] <= _GAP and previous[1] <= u and previous[2] > t and previous[2] == r:
            if u != previous[1]:
                block.change = t
            block.right, block.used = t, u
            if t-block.left >= 3600:
                block.closed = True
                blocks.append(block)
                block = _Block(t, u, t, u, block.change, segment)
        else:
            segment += 1
            block = _Block(t, u, t, u, t, segment)
        previous = t, u, r
    if previous and stamp-previous[0] <= _GAP and stamp < previous[2]:
        blocks.append(block)
    return blocks


def _assign(c, blocks, low, stamp):
    # t é o início de um bucket de exibição, não o início do consumo.
    starts = [b.left for b in blocks]
    ends = [b.right if b.closed else stamp for b in blocks]
    overlaps = [0] * (len(blocks)+1)
    for key, first, last, origin, provider, model, inp, rd, outp, wr in c.execute('''
            select rowid,first_at,last_at,origin,provider,model,inp,rd,outp,wr
            from ledger where last_at>=? and first_at<=? and origin is not 'outro provedor' ''', (low, stamp)):
        if type(first) is not int or type(last) is not int or first > last:
            return False
        # Uma linha no segundo exato da leitura pertence ao bloco anterior.
        i = bisect_left(starts, first)-1
        if i >= 0 and starts[i] < first <= last <= ends[i]:
            cost = _cost(model, inp, rd, outp, wr)
            if origin != 'assinatura' or provider != 'openai-codex' or not cost:
                blocks[i].conflict = True
            else:
                blocks[i].rows.append((key, first, last, cost))
        else:
            # Não fracionar acumulados que cruzam limites nem treinar sem eles.
            overlaps[bisect_left(ends, first)] += 1
            overlaps[bisect_left(starts, last)] -= 1
    active = 0
    for b, delta in zip(blocks, overlaps):
        active += delta
        if active:
            b.conflict = True
    return True


class _Fit:
    def __init__(self):
        self.train = deque(maxlen=48)
        self.checks = deque(maxlen=6)

    def scale(self):
        if len(self.train) < 6 or sum(y for x, y in self.train) < 6:
            return None
        return fsum(x*y for x, y in self.train) / fsum(x*x for x, y in self.train)

    def status(self):
        if not self.scale():
            return 'coletando'
        total = sum(y for err, y in self.checks)
        if len(self.checks) < 3 or total < 2:
            return 'validando'
        # Exigir erro médio <= 1 pp, ganho sobre prever zero e sem ruptura recente.
        error = fsum(err for err, y in self.checks)
        if error > len(self.checks) or error >= total or self.checks[-1][0] > 1.5:
            return 'divergência'
        return 'calibrado'

    def observe(self, x, y):
        rate = self.scale()
        if rate and (x or y):
            self.checks.append((abs(rate*x-y), y))
        if x:
            self.train.append((x, y))


def _infer(blocks, meta, stamp, *, attribution=False):
    fit = _Fit()
    changes = []
    carry = 0
    end = segment = None
    for b in blocks:
        if attribution and segment != b.segment:
            fit = _Fit()
            segment = b.segment
            carry = 0
        if b.left != end or b.change >= b.left:
            carry = 0
        end = b.right
        if b.conflict:
            carry = 0
            if not b.closed:
                meta['status'] = 'dados parciais'
            continue
        status = fit.status()
        rate = fit.scale()
        y = b.used-b.base
        x = fsum(row[3] for row in b.rows)
        if status == 'calibrado':
            # Confrontar só o trecho já medido. O restante é projeção até stamp.
            measured = rate*fsum(cost for _, _, last, cost in b.rows if last <= b.right)
            tail = rate*fsum(cost for _, first, _, cost in b.rows if first > b.right)
            if (abs(measured-y) > 1+1e-9 or (y and not measured) or tail > 100-b.used
                    or any(first <= b.right < last for _, first, last, _ in b.rows)):
                status = 'divergência'
                carry = 0
            else:
                # Uma leitura repetida não apaga os incrementos subinteiros.
                # Nova marca inteira ancora de novo, sem imputar uso anterior.
                carry += rate*fsum(cost for _, first, last, cost in b.rows if b.change < first and last <= b.right)
                if carry >= 1 or carry+tail > 100-b.used or rate*x > 100-b.base:
                    status = 'divergência'
                else:
                    changes.extend((rate*cost, key) for key, _, _, cost in b.rows)
                    if not b.closed and (carry or tail):
                        meta.update(estimate=round(100-b.used-carry-tail, 6), estimated_at=stamp)
        else:
            carry = 0
        if b.closed:
            fit.observe(x, y)
        else:
            meta['status'] = status
    return changes


def update(c, epoch, stamp):
    """Transação e retenção pertencem à ponte. Não abre arquivos nem faz commit."""
    if type(epoch) is not int or type(stamp) is not int or not 0 < epoch <= stamp:
        raise ValueError('corte inválido')
    low = max(epoch, stamp-90*86400)
    tables = {row[0] for row in c.execute("select name from sqlite_master where type='table'")}
    attempts = observed = 0
    if 'signal_attempt' in tables:
        attempts, observed = c.execute('''select count(*), coalesce(cast(max(received) as integer),0)
            from signal_attempt where received>=? and received<? and available_at between ? and ?
            and (started is null or (started>=? and started<?))
            and (pre_received is null or (pre_received>=? and pre_received<?))
            and (ended is null or (ended>=? and ended<?))''',
            (low, stamp+1, low, stamp, low, stamp+1, low, stamp+1, low, stamp+1)).fetchone()
    meta = dict(attempts=attempts, observed=observed, estimate=None, estimated_at=0, status='sem leitura')
    c.execute('update ledger set pp=null where pp is not null')
    # reconciliation resume também sessões pré-corte; não é sinal de uso V2.
    if 'coverage' in tables and c.execute('select 1 from coverage where t between ? and ? and not ok limit 1', (low,stamp)).fetchone():
        meta['status'] = 'dados parciais'
        return meta
    import groupfit
    if 'reconciliation' in tables and groupfit.unscoped(c,stamp):
        meta['status']='dados parciais'
        return meta
    blocks = _windows(c, low, stamp)
    if blocks:
        if not _assign(c, blocks, low, stamp):
            meta['status'] = 'dados parciais'
            return meta
        # Preserve the legacy balance monitor. Its historical scale cannot
        # authorize per-row shares after a gap, correction or renewal.
        changes = _infer(blocks, meta, stamp)
        if blocks[0].segment != blocks[-1].segment:
            changes = _infer(blocks, {}, stamp, attribution=True)
        c.executemany('update ledger set pp=? where rowid=?', changes)
    return meta

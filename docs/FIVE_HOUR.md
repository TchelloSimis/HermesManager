# Saldo da janela de 5 horas

O saldo vem do contador de uso da própria janela. Se ele indicar 76% de uso, restam 24% **dessa franquia**. Não se convertem tokens, chamadas, custos nem percentuais da semana em saldo de 5 horas. A ausência de uma leitura não significa consumo zero.

`FiveHour.predict(samples, now, mini)` é Kotlin puro. Não lê o relógio, não acessa a rede ou o banco e não grava previsões no histórico semanal. O chamador fornece as leituras de `Store.loadFive()`, o instante de corte e, se disponível, a função de inferência do mesmo Chronos-3 Mini usado para a semana.

## Medição e validade

- Cada entrada é um `LongArray` com `[t, Double.doubleToLongBits(used_percentage), resets_at]`. Tempos em segundos Unix UTC. Exige `0 < t <= now` (até o ano 9999 UTC), uso finito de 0 a 100 e renovação em `(t, t + 18000]`.
- A série da ponte tem até 20.160 leituras em 70 dias. Antes de selecionar a leitura mais nova de cada bloco UTC de cinco minutos, o motor exclui dados futuros, inválidos ou com 70 dias ou mais. A última leitura válida define `at`, `reset` e `left`. Sem leitura ou a partir de `reset`, o resultado é `null`: não se presume que uma nova janela começou cheia.
- Até a idade de 900 segundos a leitura ainda é recente. Depois disso, `stale` sinaliza que o saldo é antigo. Preserva-se o histórico, sem chamar o modelo nem prever. Saldo esgotado também é uma medição, não uma previsão.
- `history` contém **saldos medidos**, nos horários originais, apenas do [ciclo observado](RESETS.md). Não há ponto artificial no começo. `gaps` contém o instante da primeira leitura depois de cada quebra: não ligar esse ponto ao anterior.

Um passo válido exige blocos vizinhos, distância entre 150 e 450 segundos, mesma renovação, uso anterior inferior a 100% e contador não decrescente. Essa tolerância admite variação de coleta, mas rejeita, por exemplo, leituras separadas por um segundo em lados opostos da fronteira de um bloco. Uma queda no contador interrompe a série de diferenças; não prova renovação. Um valor repetido abaixo de 100% é um zero observado. Depois do esgotamento, a demanda é desconhecida.

## Habitual: referência, não previsão

`usual` compara o **saldo observado** em janelas passadas na mesma fase. A grade começa em `cycleStart` (normalmente `reset - 18000`, ou a nova base após uma restauração antecipada) e tem até 60 posições, uma por intervalo de 300 segundos, sem incluir a renovação. Cada ciclo anterior fornece, no máximo, a leitura mais recente de cada intervalo. Calcula-se a mediana ponderada desses saldos por intervalo, inclusive quando só uma parte das janelas foi observada. Uma mediana não depende de existir previsão nem de haver leituras recentes no ciclo atual. Não se usam o saldo de hoje, o ritmo, o pico ou a trajetória de hoje para escolher a referência.

O corte é o início da janela atual, não a última leitura. Excluem-se o bloco UTC que atravessa o corte e janelas que sairiam da retenção durante o ciclo atual. A referência permanece igual conforme o ciclo avança, dados o mesmo histórico anterior e o mesmo fuso. É um corte por **instante da leitura**: a entrada não informa quando uma correção de dados antigos chegou ao aparelho. Uma correção histórica ou uma troca de fuso pode mudar o resultado de um novo cálculo.

Fases sem suporte ficam ausentes. Não desenhar linha entre duas chaves separadas por mais de 300 segundos, nem continuar até o reset. Os conjuntos observados podem variar por fase; as medianas não são forçadas a acompanhar a curva prevista. `usualCycles` é o menor número de ciclos distintos que contribuíram para um ponto exibido, ou zero sem referência.

### Comparabilidade e suporte

Tanto o Habitual quanto as estimativas pessoais usam ciclos anteriores encerrados e não sobrepostos. Vale uma contribuição por ciclo e por ponto. O fuso é o local do aparelho (`ZoneId.systemDefault()`), com as regras do instante considerado. Comparam-se dias úteis com dias úteis e fins de semana com fins de semana, sem calendário de feriados. A distância no relógio é circular (23:50 e 00:10 distam 20 minutos); diferenças maiores que quatro horas ficam fora. O peso cai pela metade a cada 14 dias de idade e a cada duas horas de diferença local. No Habitual, a comparação é por fase, e a idade é a distância entre inícios de ciclo; na previsão, comparam-se as origens.

Exigem-se pelo menos **cinco ciclos distintos** e tamanho efetivo `(Σw)² / Σ(w²) >= 4` após a ponderação, por ponto. Assim, muitos exemplos com peso ínfimo não bastam quando um único ciclo domina. Sem suporte não há estimativa pessoal; o Mini tem seu próprio critério de cobertura.

## Previsão de saldo

Os dois métodos exigem seis passos recentes contínuos. Os alvos partem de `at`, com a condição `now < alvo <= reset`.

1. **Chronos-3 Mini** só produz os horizontes nativos de **30, 120 e 240 min**. A entrada `[1,336]` cobre 28 horas de diferenças de uso a cada cinco minutos. Atribui-se cada diferença ao bloco de fechamento; lacunas e trocas de ciclo ficam como `NaN`. São necessários ao menos 96 passos observados, incluindo os seis finais. A saída `[3,3]` contém P10/P50/P90 da demanda acumulada em 6, 24 e 48 passos. Forma errada, quantis negativos, não finitos ou fora de ordem invalidam a matriz. Não há reexportação nem alteração de pesos.
2. **Histórico pessoal** estima diretamente o saldo **a cada 5 minutos**, da leitura até o último passo anterior à renovação. Com duas horas restantes e suporte suficiente, há 23 prazos antes da renovação e um possível ponto de fim de ciclo em +120 min. Também pode estimar os três horizontes nativos quando o Mini está ausente, não tem cobertura ou falha. Não interpola saídas do modelo, não repete a última estimativa e não inventa uma leitura de renovação. O ponto de 270 min raramente cabe: com seis passos exatos desde o início da janela já restam no máximo 270 min; uma pequena variação de coleta pode deixar mais tempo.

O gráfico liga apenas prazos consecutivos de cinco minutos e mostra a faixa entre quantis. Uma previsão isolada permanece um ponto. Para cada horizonte, o método pessoal fixa a origem histórica na fase equivalente ou até um passo antes, escolhendo a mais próxima em que o alvo caiba **dentro** da janela histórica. Uma lacuna no caminho ou no alvo descarta a trajetória, sem procurar uma origem alternativa. A continuidade é obrigatória dos seis passos anteriores até o alvo. O motor compara, na escala `ln(1 + consumo)`, os dois últimos períodos de 15 minutos na ordem em que ocorreram e quanto o último caiu em relação ao pico móvel de 15 minutos no trecho contínuo de até uma hora. A soma `d` das três diferenças absolutas multiplica o peso por `exp(-d)`; diferenças acima de 3 são excluídas. Os quantis ponderados são do **consumo total de cada trajetória** até o alvo, nunca somas de quantis parciais.

`future` armazena trios de saldo baixo, central e alto: `left` menos a demanda P90, P50 e P10, respectivamente, com piso zero. Primeiro se fixam os horizontes nativos, preservando o mais próximo quando dois discordam. Depois se limitam os outros pontos, por quantil, aos saldos vizinhos já fixados. Isso impede aumentos sem deixar uma estimativa adicional alterar uma âncora nativa. `sources` indica o método de cada ponto e sinaliza `ajustado` se houve correção de monotonicidade. `source` resume os métodos ou indica `Última leitura`. Um alvo nativo exatamente no reset representa o fim da janela antiga, não o saldo da próxima.

`linear` contém, para as mesmas chaves de `future`, o saldo de controle: consumo dos seis últimos passos (30 min na grade) dividido por seis, multiplicado pelos passos até o alvo e subtraído de `left`, limitado a zero. Não é alternativa de previsão. O motor deixa `scores` vazio; o diário prospectivo é responsável pelos erros por horizonte. As faixas são **experimentais**: não quantificam probabilidade de bloqueio e não garantem cobertura.

## Validação sintética

`tests/forecast/FiveHourTest.kt` expõe `FiveHourTest.main` para o teste JVM. Só a inferência é substituída; em compilação isolada sem o diário, basta declarar `object ShortAccuracy { class Score }` no mesmo pacote em um arquivo temporário fora da árvore. Os casos cobrem a série de 20.160 entradas, corte temporal, falhas e grade do Mini, independência das âncoras, quantis diretos, ajustes, proximidade da renovação, lacunas, correções, picos, fuso, suporte efetivo e Habitual parcial e congelado.

O teste de origem móvel simula uma desaceleração recorrente. Usa sete ciclos finais com uma origem por ciclo, fornecendo apenas os ciclos anteriores e a janela atual até a origem. Confere também que incluir linhas posteriores com o mesmo corte não altera as previsões. Compara o erro absoluto médio em pontos percentuais da mediana pessoal e do controle linear nos mesmos alvos observados. Não atribui um desfecho no reset. A série foi construída para exercitar esse padrão; **não mede precisão real**, não executa o ONNX e não substitui a avaliação prospectiva no aparelho.

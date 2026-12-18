# Fronteiras observáveis do plano

O app recebe **instante, percentual usado e próxima renovação** (`t, u, r`) de cada janela, não um histórico de resgates. Calcula `saldo = 100 − u` de novo a cada leitura. Não soma créditos, não infere o motivo nem desloca o prazo por conta própria. Semana e 5 h são independentes. Um contador ausente não é zero.

[Como funcionam as restaurações no Codex](https://help.openai.com/en/articles/20001498-how-resets-work-in-codex): uma janela já cheia não reinicia pelo resgate. Os prazos podem mudar e uma segunda restauração pode ocorrer pouco depois da primeira. **A data sozinha não comprova o uso de um reset.** Os critérios abaixo são cortes de comparação do Manager, não regras de elegibilidade do provedor.

## O que corta cada série

| Entre duas leituras da mesma janela | Tratamento |
|---|---|
| `r` mudou, mesmo por poucos segundos, inclusive com saldo igual ou menor | Usar o novo prazo e separar as janelas. O protocolo V2 traz segundos Unix, não uma contagem regressiva arredondada. Uma mera revisão da estimativa também pode causar esse corte conservador. |
| `u` positivo volta a zero, ou cai mais de 5 pontos percentuais, mesmo sem mudar `r` | Nova base observada. A margem de 5 p.p. para quedas **parciais** é uma heurística, não prova de restauração. |
| Queda menor ou igual a 5 p.p. sem zerar e com `r` igual | Atualizar o saldo e quebrar o trecho contínuo, sem trocar o início do ciclo. |
| Lacuna, prazo expirado ou leitura anterior com 100% **usado** | Não calcular consumo através da interrupção. Uma lacuna ou a permanência no teto não inicia outro ciclo. Sem leitura de um prazo válido, não projetar uma nova janela cheia. |
| `u` e `r` iguais, abaixo do teto, coleta contínua | Delta zero. Sem outra evidência, não há como distinguir inatividade de restauração seguida de consumo equivalente. |

Exemplo sintético: às 10h o uso de 5 h passa de 90% a 0%, chega a 5% e às 10h30 volta a 0%. Mesmo se `r` não variar, há duas novas bases e o último saldo é **100%**, não 200%. Se a semana permanece com 0% usado e o mesmo prazo, seu início não muda. Se a coleta só observar 5% antes e 5% depois, uma alteração em `r` ainda separa as comparações; sem ela, não há sinal do evento. Leituras substituídas antes da sincronização também podem esconder mudanças.

## Integração Android

- **Semana:** `Pace.cycleStart` é a primeira leitura do ciclo observado. Usar `Screen.cycle(p)` para o recorte do gráfico, a atividade e o ranking; não recuar até `reset − WEEK` para selecionar dados. `Pace.begin` é apenas o início do trecho contínuo mais recente. `breaks` e `span` impedem que uma trajetória ou emissão atravesse uma quebra, mesmo se os valores voltarem aos originais. A referência semanal parte do saldo medido em `cycleStart`, não de 100% presumidos. A referência inicial, quando não há histórico anterior suficiente, parte do saldo da emissão.
- **5 h:** `FiveHour.Result.cycleStart` é um campo Java público, fora dos construtores. O padrão é `reset − 18_000L`. Se a nova janela sobrepõe uma leitura anterior ou o prazo anterior ainda estava em vigor, vale a primeira leitura após o corte. Usar `maxOf(f.cycleStart, f.reset - 18_000L)` no eixo e no ranking, até `f.at + 1` exclusivo para atividade. `history` contém só saldos realmente lidos desde esse início. A fase do Habitual e dos análogos é contada a partir dele; o fim continua sendo `reset`. Em janelas anteriores truncadas, aproveitar o prefixo comparável sem juntar um sufixo reiniciado às fases antigas nem duplicar o suporte.
- **Consumo e previsão:** leituras a até 900 s na semana; na janela curta, blocos UTC vizinhos com 150–450 s de distância. Diferenças usam `u` diretamente. Um intervalo cortado fica ausente (`NaN` no Mini), nunca negativo nem imputado como zero. Permanecem disponíveis incrementos válidos de ambos os lados, mas nenhuma trajetória pode cruzar a fronteira. Os seis últimos passos do Mini precisam estar íntegros.
- **Avaliação:** preservar emissões históricas. Na semana, exigir `p.span(origem, leituraDoAlvo).isFinite()` além de conferir prazo e vencimento. Em 5 h o diário também verifica a origem, o caminho até o primeiro desfecho elegível e a continuidade do controle linear na emissão. `Score.cycles` conta ciclos observados distintos, não só datas de renovação nem cada lacuna. Nenhum dos contadores indica quantos resets foram resgatados.
- **Persistência:** sem novo evento ou alteração do protocolo. Permanecem os limites de 90 dias para a semana e 70 para 5 h. `Journal.setup` chama `SyncImage.setupShares(db)` na mesma transação, depois de `ShortAccuracy.setup(db)`.

As regressões sintéticas estão em `CounterTest`, `ProjectionTest`, `FiveHourTest` e `AccuracyChecks`. Elas verificam a segmentação e o uso dos dados, não a precisão real do modelo nem a ocorrência de eventos no provedor.

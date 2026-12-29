# Uso estimado por conversa e rotina

### Como a ponte Pace 1.5.12 estima o uso semanal

A lista mostra o percentual de cada conversa, rotina ou modelo. Os critérios abaixo são internos: o aplicativo identifica a métrica como estimativa e indica quando faltam dados para completar uma soma.

- **Calibrada:** o cálculo tem suporte do medidor. Isso não significa que o provedor informou o gasto exato daquela conversa.
- **Provisória:** há dados para uma primeira aproximação. A próxima sincronização pode mudar o valor. Um subtotal que inclua uma parcela provisória também é provisório.
- **Indisponível:** falta uma escala utilizável ou não há informação suficiente para associar o trabalho a uma conversa, rotina ou modelo. Um campo sem valor não equivale a consumo zero.

**Estimativa semanal provisória.** Com registros conciliados, a ponte usa os tokens de entrada, de saída e de cache e a taxa do último ajuste sustentado pelo medidor, por até sete dias. Na falta de um ajuste validado, a escala inicial exige pelo menos três intervalos ativos contínuos e dois pontos de avanço observados. A previsão pode aparecer antes da próxima leitura, inclusive depois de uma renovação. A cada imagem ela é recalculada, substituída ou retirada se houver conflito. Sem um vínculo confiável ou uma escala utilizável não há número.

O vetor opcional `weekly_hint` acompanha as linhas de `ledger`. Se houver `pp`, o mesmo valor em `weekly_hint` apenas o identifica como provisório. Se não houver `pp`, a previsão é só para exibição. Ela não entra no saldo observado, no treino, no rateio ou na janela de 5 h. Clientes antigos leem os campos anteriores normalmente.

A previsão pode ficar acima ou abaixo do avanço observado. Uma renovação não leva o consumo anterior para o novo ciclo. Confiança não é cobertura: um valor pode ser provisório e ainda não abranger todos os intervalos.

### Consumo e cobertura

Em **Ajustes → Uso do plano**, os totais de conversas e rotinas somam os valores das respectivas listas antes do arredondamento, inclusive as parcelas disponíveis de estimativas parciais. Se houver atividade estimada após a última leitura, o app avisa. Uma interrupção entre leituras comparáveis do mesmo ciclo permite mostrar a variação líquida, mas não reconstruir o histórico nem dividir esse consumo entre as conversas.

Quando a medição é contínua, a divisão do uso medido considera apenas as estimativas completas até a última leitura. Cada conversa ou rotina entra uma vez, com suas delegações. **Não identificado** é a diferença entre o uso observado e a soma dessas estimativas antes do arredondamento. Se a soma ultrapassar a leitura, o app omite a barra e a diferença em vez de exibir um valor negativo.

As listas abaixo também incluem estimativas pela atividade e trabalho posterior à leitura. Por isso, a soma das linhas pode diferir da divisão acima. Toque em um valor com seta para abrir as parcelas. O limite de 5 h não reutiliza percentuais semanais.

Uma leitura mede o **uso da conta**. Ela não identifica a conversa que consumiu a franquia. Um ponto percentual (pp) aqui significa 1% do limite da janela indicada. As parcelas são estimativas, não medições de cobrança. Ausência significa **sem estimativa**, nunca zero. Em **Atividade → Conversas**, a lista, o detalhe, os modelos, os subagentes e o subtotal do filtro mostram **até HH:mm** quando só faltam registros posteriores à última leitura. Se há lacunas até essa leitura, a soma conhecida aparece como **parcial**. Nenhum desses subtotais substitui uma estimativa completa em **Uso do plano**. Os contadores continuam disponíveis.

## Contrato da ponte

`estimates.shares(c, provider, epoch, stamp, short)` devolve `{rowid_privado: pontos_estimados}` na transação de leitura do `freeze`. Não grava na base, não mantém estado entre imagens e não consulta contas, mensagens, configurações externas ou relógio. `stamp` é o instante da coleta; não é a hora da requisição. Só valem dados posteriores ao marco. Tabelas ou colunas de evidência ausentes resultam em `{}`.

| Provedor | `short` | Série e destino |
|---|---|---|
| `codex` | `False` | `samples` dos últimos 90 dias; posição 16 da linha pública de `ledger` |
| `codex` ou `anthropic` | `True` | Somente o ciclo vigente de `five_hour`; vetor opcional `short_pp`, alinhado às linhas da página |
| `anthropic` | `False` | A função devolve `{}`. A semana continua no fluxo original `update` / `claude-v1`. |

A chave local serve para juntar os valores **antes** de remover o `rowid` da projeção. Não se usa posição consecutiva, ID da conversa nem nome do modelo como chave de transporte. A linha continua com 17 campos. Os pontos curtos nunca vêm de `ledger.pp`; nenhum ponto recalcula o saldo ou altera `pace2`, a evidência da assinatura ou a autoria. A soma por conversa inclui cada intervalo atribuído uma vez, inclusive quando houver delegação.

## Fronteiras e evidência

- Cada exemplo compara duas leituras consecutivas em `(esquerda, direita]`, com o mesmo instante de renovação válido, uso não decrescente e ambos os valores abaixo de 100%. Queda, mesmo pequena e com renovação igual, troca de renovação, saturação, leitura inválida ou lacuna interrompem o ajuste. Não se presume a causa de uma correção. A semana preserva estimativas históricas de trechos válidos e não atravessa lacunas maiores que 900 s.
- Em 5 h vale a última leitura válida **exportável** de cada bloco UTC de 300 s, segundo `telemetry.five_extension` (retenção de 70 dias). Uma leitura de um ciclo ainda vigente satisfaz `t > stamp − 18000`; restringir a consulta a esse trecho evita carregar novamente o histórico. Usa-se apenas o sufixo da mesma renovação sem queda. Exigem-se blocos vizinhos, 150 a 450 s entre leituras e última leitura com até 900 s, anterior à renovação e sem esgotamento. Não se treina com ciclos anteriores.
- São necessários vínculo com o provedor, cobertura válida na coleta, ambiguidade delimitada e origem `assinatura`. Uma linha cumulativa deve caber inteira em um único intervalo; se cruzar uma fronteira, bloqueia todos os intervalos tocados. Um provedor claramente distinto não recebe pontos. Origem indefinida, atividade no arquivo sem correspondente local, lacuna de evidência Claude, consumo sem trabalho elegível ou trabalho sem avanço do medidor interrompem o ajuste isolado. Não há projeção entre a última leitura e `stamp`.

## Calibração isolada e abstenção

Treino e validação usam somente intervalos com um único lançamento elegível. O alvo é o avanço medido na própria janela. O ajuste é linear sem intercepto, por mínimos quadrados:

- **Codex:** exige `openai-codex`, modelo público GPT ou série o aceito pela ponte, operação conhecida, chamadas positivas e contadores íntegros. A rota estatística é o par modelo/operação; o identificador privado inclui sessão e início e não pode ser reutilizado entre trabalhos. As variáveis são entrada, saída, leitura e escrita de cache. Raciocínio já está na saída. Não há tabela de preços, razão fixa entre tipos de token nem rateio do delta. Uma coluna sempre nula precisa continuar zero. Colunas exatamente proporcionais só permitem prever a mesma proporção. Rejeitam-se sistemas singulares, pivôs normalizados abaixo de `10⁻⁶` e coeficientes não positivos.
- **Claude 5 h:** uma escala própria sobre o custo de referência de `_cost`. Exige a prova `claude_rows` vinculada por linha, rota e início, com modelo canônico correspondente e TTL conhecido quando há escrita. Não importa a calibração semanal nem considera preço público como prova de assinatura.

O ajuste usa até 48 exemplos, com pelo menos seis trabalhos, 6 pp e dois exemplos por variável independente. Os coeficientes ficam congelados durante a validação. Nas últimas seis verificações isoladas, exigem-se pelo menos três posteriores ao treino, 2 pp, variação tanto nas previsões como nos alvos e erro absoluto total menor que **ambos** os controles: prever zero e prever a média de treino. Cada erro deve ser no máximo 1 pp e no máximo 25% do avanço observado. Uma falha descarta o ajuste da rota, sem incorporar aquele salto.

Só um trabalho **posterior** à validação pode receber pontos. A leitura final serve de veto, não de fator de escala. Trabalhos concorrentes não alimentam o ajuste **isolado**: exigem todas as rotas já validadas, com a soma das previsões dentro das mesmas tolerâncias. Não se publica se a previsão atingir 100% com o saldo anterior ou se o acumulado atribuído ultrapassar o uso observado no trecho. Coincidência sistemática com atividade externa não observável ainda pode enganar o teste; isso limita a interpretação das parcelas.

Em 5 h, a soma de `short_pp` não ultrapassa a soma dos avanços medidos em intervalos contínuos com trabalho elegível no ciclo atual, limitada também pela diferença entre a última leitura e a primeira desse trecho. Não se usa consumo prévio à primeira leitura, em lacunas, após a última leitura ou de outro ciclo. Se o próximo intervalo não couber, não se publica a parcela; não há ajuste proporcional.

A leitura percorre cursores ordenados de amostras, lançamentos e arquivo, sem consulta por linha. Além do mapa de saída, há no máximo 64 ajustes simultâneos e, por intervalo, até 2.048 lançamentos elegíveis e 2.048 identidades locais. Excesso interrompe a calibração em vez de repartir uma amostra truncada.

## Trabalho concorrente (Codex, ponte 1.4.0)

`groupfit.py` percorre as mesmas leituras em ordem. Um segundo par de cursores reúne lançamentos e atividade em blocos disjuntos `(início, fim]`: o fim é a primeira leitura a partir de **2 h** na semana ou **15 min** no limite de 5 h. A duração não depende do avanço observado. Uma lacuna descarta o trecho incompleto; troca de ciclo, queda ou leitura inválida também apagam treino e validação. Não há ajuste entre janelas. Uma linha que atravessa várias coletas de cinco minutos pode entrar inteira no bloco, nunca em dois. Nenhuma parte aberta entra na contagem de treino.

- O bloco precisa de pelo menos dois lançamentos elegíveis e de cobertura do arquivo por agente e sessão. Provedores comprovadamente distintos não entram na regressão. Origem incerta, acumulado que atravessa a fronteira, modelo ou operação sem suporte e atividade sem correspondência vetam o bloco. Ambiguidade antiga sem delimitação segura ou cobertura incompleta na coleta vetam a janela. A captura V2 revoga a origem de assinatura em todas as linhas da sessão divergente na mesma transação; um conflito assim delimitado não invalida outros blocos.
- `prompt_suggestion` é uma operação auxiliar. Não entra na subtração do total principal da sessão. O reconhecimento não restitui origem a lançamentos antigos nem converte tarefas desconhecidas em evidência de assinatura.
- Cada coluna soma **um** contador de **um** par modelo/operação (até oito pares). A regressão positiva, sem intercepto, usa o avanço do bloco como alvo. Exige ao menos três ocorrências por coluna não nula e dois blocos por variável independente. Colunas proporcionais de rotas diferentes ou proporções que não se sustentam em cada lançamento impedem identificar parcelas. Não se divide o avanço pelo total de tokens nem se ajustam as previsões à soma medida.
- Treino: 6 a 48 blocos, pelo menos 6 pp. Um bloco com trabalho e avanço zero pode informar o ajuste, porque os extremos do medidor são arredondados. Exige-se erro de até 1 pp por bloco. Congelam-se os coeficientes antes de conferir de três a seis blocos seguintes com pelo menos 2 pp no conjunto. É preciso observar novamente as variáveis, ter alvos e previsões variáveis, superar em erro absoluto os controles zero e média do treino e manter o erro acumulado com sinal em até 1 pp. Uma divergência acima de 1 pp ou uma composição não suportada interrompe o ensaio sem absorver aquele bloco.
- A primeira publicação possível é em **outro** bloco, posterior à validação, com avanço positivo, novamente verificado. O método isolado tem prioridade: mesmo uma única parcela isolada impede completar o bloco com o segundo estimador. O acumulado de grupo junto às parcelas já emitidas precisa caber no orçamento observado; a mesma medição não acrescenta crédito duas vezes. Uma validação aprovada não implica atribuição em todos os blocos. A conferência é sobre a soma; não comprova a parcela individual nem exclui atividade externa correlacionada.

### Estado por janela

O campo opcional `attribution_v2`, só na primeira página, contém no máximo uma linha por janela vigente com leitura válida: `[janela, motivo, treino, validação, atribuídos, excluídos, divergências, ativo]`. `janela` é `week` ou `5h`; as cinco contagens são inteiros de 0 a 1.000.000. Treino e validação contam blocos distintos do ensaio atual. Atribuídos são blocos que receberam parcelas do grupo, não linhas, e podem também contar como verificações posteriores. Exclusões e divergências podem se sobrepor. As contagens de publicação, exclusão e divergência percorrem o histórico considerado, que na semana pode incluir ciclos concluídos. `ativo` é verdadeiro apenas com `active`.

| Motivo | Interpretação |
|---|---|
| `no_activity` | Nenhum trabalho observado no trecho. |
| `collecting` / `validating` | Aguarda mais blocos para treino ou conferência posterior. |
| `ambiguous` / `coverage` | Origem incerta ou registros incompletos; conferir a coleta. |
| `insufficient` | Pouca atividade, avanço, variação ou suporte posterior. |
| `unidentified` | Falta distinguir as contribuições ou há uma composição sem suporte. |
| `unstable` | Previsões divergentes ou sem ganho sobre os controles. |
| `active` | Modelo de grupos validado. |

`calibration` continua independente e só divulga as operações isoladas reconhecidas pelo leitor anterior. Em particular, não inclui `prompt_suggestion`. Ambas as extensões dispensam gravação de novos dados na ponte.

## Progresso da calibração isolada

A partir da ponte 1.3.0, a **primeira página** de uma imagem V2 pode trazer `calibration`. Cada linha tem sete campos, por exemplo `["5h", "gpt-5.3-codex", "principal", 6, 12.0, 3, true]`:

- janela (`week` ou `5h`), modelo público e operação (`principal`, `voice_chat`, `approval`, `background_review`, `compression`, `title_generation` ou `vision`);
- quantidade de exemplos ainda no treino (1–48) e soma em pp dos avanços medidos **nesse treino**;
- quantidade de verificações mantidas (0–6) e resultado atual de `_Trial.ready()`. Três verificações não garantem aprovação. Estar pronto não significa que já exista uma parcela publicada.

`shares(..., progress=lista)` acrescenta o estado final dos mesmos ajustes que calculam as parcelas. A primeira observação isolada já pode aparecer. Não há segundo treino, histórico paralelo nem contagem inferida das linhas com pontos. Se uma verificação falhar, a rota fica ausente até começar outro treino. Uma renovação encerra o progresso anterior, sem apagar as parcelas históricas válidas. A escala comum de Claude em 5 h e o fluxo semanal `claude-v1` não fornecem ensaios por modelo/operação; continuam sem essa extensão.

São no máximo 64 pares distintos por janela. Não se enviam chaves privadas de rota, autores, títulos, coeficientes ou lançamentos individuais nessa extensão. Ela não muda os seis tamanhos do protocolo nem as linhas do `ledger`. Um app antigo pode ignorá-la; uma ponte antiga ou sem evidência não fornece progresso. Ausência não equivale a uma contagem zero.

No Android, o primeiro bloco validado acompanha o checkpoint local, com soma de verificação. A publicação só ocorre na transação da última página, após conferir os intervalos, os avanços e a quantidade de lançamentos de assinatura do modelo na mesma imagem. A leitura offline usa o último conjunto completo, até a renovação de cada janela. Uma nova imagem completa sem a extensão limpa o progresso; uma resposta `unchanged` não pode substituí-lo. A migração local preserva as páginas em andamento e exige uma imagem completa antes de reutilizar a confirmação de uma versão anterior. Não há migração no banco da ponte.

## Limites das coletas

Nas novas coletas Codex, quando um contador de várias chamadas avança depois de uma leitura confirmada, o intervalo começa **após** essa leitura. Na escala de segundos inteiros, o primeiro segundo admissível é o seguinte. Isso não muda o início observado de uma operação, nem reescreve registros anteriores. Uma operação que de fato atravessa a divisão entre dois blocos continua impedindo o uso desses blocos.

## Verificação sintética

Na raiz do pacote, com o Python da ponte e `TMPDIR` privado:

```sh
python -B -m unittest discover -s bridge -p 'test_window_attribution.py'
python -B -m unittest discover -s bridge -p 'test_groups.py'
```

A série construída tem seis intervalos de treino, três de validação e três de avaliação temporal. Só os últimos recebem pontos. Erro absoluto médio em pp nesses três alvos:

| Série | Modelo | Prever zero | Média de treino |
|---|---:|---:|---:|
| Codex 5 h | 0 | 2 | 0,667 |
| Codex semanal | 0 | 1 | 0,333 |

O exemplo é linear por construção; **não estima a precisão real**. Ao alterar o último avanço de 2 para 2,1 pp, a previsão permanece 2 pp. Outro teste produz 4 e 5 pp para dois trabalhos simultâneos com o mesmo total de tokens e composições distintas. As verificações exercitam também a captura de sessões distintas, a paginação real com lacunas nos `rowid`, a abstenção e a leitura SQLite em `mode=ro`.

No cenário concorrente de `test_groups.py`, dois lançamentos atravessam as coletas de cada bloco. A ponte 1.3.0 não atribuiu nenhum dos 24 lançamentos; a 1.4.0 atribuiu os seis dos três blocos finais. Outro cenário cobre 30 h com 15 avanços de 1 pp, incluindo blocos estáveis e trabalho simultâneo. São testes sintéticos, não uma previsão de cobertura para outra conta.

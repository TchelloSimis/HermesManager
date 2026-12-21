# Uso estimado por conversa

Uma leitura mede o **uso da conta**. Ela não identifica a conversa que consumiu a franquia. Um ponto percentual (pp) aqui significa 1% do limite da janela indicada. As parcelas são estimativas verificadas contra a leitura posterior, não medições de cobrança. Ausência significa **sem estimativa**, nunca zero. Se faltam parcelas de uma conversa, o app não exibe uma soma incompleta como o percentual dela. Os contadores continuam disponíveis.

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
- São necessários vínculo com o provedor, cobertura válida na coleta, ausência de ambiguidade registrada e origem `assinatura`. Uma linha cumulativa deve caber inteira em um único intervalo; se cruzar uma fronteira, bloqueia todos os intervalos tocados. Um provedor claramente distinto não recebe pontos. Origem indefinida, atividade no arquivo sem correspondente local, lacuna de evidência Claude, consumo sem trabalho elegível ou trabalho sem avanço do medidor interrompem a calibração. Não há projeção entre a última leitura e `stamp`.

## Calibração e abstenção

Treino e validação usam somente intervalos com um único lançamento elegível. O alvo é o avanço medido na própria janela. O ajuste é linear sem intercepto, por mínimos quadrados:

- **Codex:** exige `openai-codex`, modelo público GPT ou série o aceito pela ponte, operação conhecida, chamadas positivas e contadores íntegros. A rota estatística é o par modelo/operação; o identificador privado inclui sessão e início e não pode ser reutilizado entre trabalhos. As variáveis são entrada, saída, leitura e escrita de cache. Raciocínio já está na saída. Não há tabela de preços, razão fixa entre tipos de token nem rateio do delta. Uma coluna sempre nula precisa continuar zero. Colunas exatamente proporcionais só permitem prever a mesma proporção. Rejeitam-se sistemas singulares, pivôs normalizados abaixo de `10⁻⁶` e coeficientes não positivos.
- **Claude 5 h:** uma escala própria sobre o custo de referência de `_cost`. Exige a prova `claude_rows` vinculada por linha, rota e início, com modelo canônico correspondente e TTL conhecido quando há escrita. Não importa a calibração semanal nem considera preço público como prova de assinatura.

O ajuste usa até 48 exemplos, com pelo menos seis trabalhos, 6 pp e dois exemplos por variável independente. Os coeficientes ficam congelados durante a validação. Nas últimas seis verificações isoladas, exigem-se pelo menos três posteriores ao treino, 2 pp, variação tanto nas previsões como nos alvos e erro absoluto total menor que **ambos** os controles: prever zero e prever a média de treino. Cada erro deve ser no máximo 1 pp e no máximo 25% do avanço observado. Uma falha descarta o ajuste da rota, sem incorporar aquele salto.

Só um trabalho **posterior** à validação pode receber pontos. A leitura final serve de veto, não de fator de escala. Trabalhos concorrentes não alimentam o ajuste: exigem todas as rotas já validadas, com a soma das previsões dentro das mesmas tolerâncias. Não se publica se a previsão atingir 100% com o saldo anterior ou se o acumulado atribuído ultrapassar o uso observado no trecho. Coincidência sistemática com atividade externa não observável ainda pode enganar o teste; isso limita a interpretação das parcelas.

Em 5 h, a soma de `short_pp` não ultrapassa a soma dos avanços medidos em intervalos contínuos com trabalho elegível no ciclo atual, limitada também pela diferença entre a última leitura e a primeira desse trecho. Não se usa consumo prévio à primeira leitura, em lacunas, após a última leitura ou de outro ciclo. Se o próximo intervalo não couber, não se publica a parcela; não há ajuste proporcional.

A leitura percorre cursores ordenados de amostras, lançamentos e arquivo, sem consulta por linha. Além do mapa de saída, há no máximo 64 ajustes simultâneos e, por intervalo, até 2.048 lançamentos elegíveis e 2.048 identidades locais. Excesso interrompe a calibração em vez de repartir uma amostra truncada.

## Progresso da calibração

A partir da ponte 1.3.0, a **primeira página** de uma imagem V2 pode trazer `calibration`. Cada linha tem sete campos, por exemplo `["5h", "gpt-5.3-codex", "principal", 6, 12.0, 3, true]`:

- janela (`week` ou `5h`), modelo público e operação (`principal`, `voice_chat`, `approval`, `background_review`, `compression`, `title_generation` ou `vision`);
- quantidade de exemplos ainda no treino (1–48) e soma em pp dos avanços medidos **nesse treino**;
- quantidade de verificações mantidas (0–6) e resultado atual de `_Trial.ready()`. Três verificações não garantem aprovação. Estar pronto não significa que já exista uma parcela publicada.

`shares(..., progress=lista)` acrescenta o estado final dos mesmos ajustes que calculam as parcelas. A primeira observação isolada já pode aparecer. Não há segundo treino, histórico paralelo nem contagem inferida das linhas com pontos. Se uma verificação falhar, a rota fica ausente até começar outro treino. Uma renovação encerra o progresso anterior, sem apagar as parcelas históricas válidas. A escala comum de Claude em 5 h e o fluxo semanal `claude-v1` não fornecem ensaios por modelo/operação; continuam sem essa extensão.

São no máximo 64 pares distintos por janela. Não se enviam chaves privadas de rota, autores, títulos, coeficientes ou lançamentos individuais nessa extensão. Ela não muda os seis tamanhos do protocolo nem as linhas do `ledger`. Um app antigo pode ignorá-la; uma ponte antiga ou sem evidência não fornece progresso. Ausência não equivale a uma contagem zero.

No Android, o primeiro bloco validado acompanha o checkpoint local, com soma de verificação. A publicação só ocorre na transação da última página, após conferir os intervalos, os avanços e a quantidade de lançamentos de assinatura do modelo na mesma imagem. A leitura offline usa o último conjunto completo, até a renovação de cada janela. Uma nova imagem completa sem a extensão limpa o progresso; uma resposta `unchanged` não pode substituí-lo. A migração local preserva as páginas em andamento e exige uma imagem completa antes de reutilizar a confirmação de uma versão anterior. Não há migração no banco da ponte.

## Verificação sintética

Na raiz do pacote, com o Python da ponte e `TMPDIR` privado:

```sh
python -B -m unittest discover -s bridge -p 'test_window_attribution.py'
```

A série construída tem seis intervalos de treino, três de validação e três de avaliação temporal. Só os últimos recebem pontos. Erro absoluto médio em pp nesses três alvos:

| Série | Modelo | Prever zero | Média de treino |
|---|---:|---:|---:|
| Codex 5 h | 0 | 2 | 0,667 |
| Codex semanal | 0 | 1 | 0,333 |

O exemplo é linear por construção; **não estima a precisão real**. Ao alterar o último avanço de 2 para 2,1 pp, a previsão permanece 2 pp. Outro teste produz 4 e 5 pp para dois trabalhos simultâneos com o mesmo total de tokens e composições distintas. As verificações exercitam também a captura de sessões distintas, a paginação real com lacunas nos `rowid`, a abstenção e a leitura SQLite em `mode=ro`.

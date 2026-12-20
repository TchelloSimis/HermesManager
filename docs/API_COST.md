# Custo equivalente de API

O valor em US$ responde a “quanto custariam estes tokens pela tarifa padrão de API?”. Não representa cobrança nem percentual da assinatura. A conta é local, inclusive para o histórico já sincronizado. Não altera o saldo, a previsão, a calibração da assinatura ou a ponte.

## Ordenação

Em Automático, cada recorte usa uma única unidade. A primeira escolha é o [percentual estimado da janela](ATTRIBUTION.md) quando todas as parcelas estão disponíveis e o total é válido. Depois vem o equivalente de API se todos os registros tiverem preço. Sem essa cobertura, permanecem os contadores, priorizando a saída. Sem contadores, os registros do assistente continuam disponíveis em Atividade.

Toque na métrica de Atividade ou de Conversas em 5 h para mudar a ordem. As preferências são independentes. Ao escolher custo manualmente, conversas com preço incompleto ficam no fim com **—**, nunca com uma soma parcial ou zero. A ficha permite trocar de métrica sem mudar a lista. O gráfico do dia mantém a unidade escolhida ao filtrar uma hora.

## Referência de preços · 2026-12-20

`android/kotlin/ApiCost.kt` contém a tabela versionada. Em uma comparação, todos os períodos usam a mesma tabela, não preços históricos. Fontes: [OpenAI Standard](https://developers.openai.com/api/docs/pricing/), [GPT-6.2 Astra](https://developers.openai.com/api/docs/models/gpt-6.2-astra), [GPT-6.1 Sol](https://developers.openai.com/api/docs/models/gpt-6.1-sol) e [Anthropic](https://platform.claude.com/docs/en/about-claude/pricing). A correspondência é por identificador explícito, não por semelhança. O sufixo `-900k` do seletor Codex do Hermes usa a tarifa do identificador base reconhecido; o tamanho da janela não é o tamanho do pedido. Rótulos anônimos ou não tabelados ficam sem preço.

- Para cada registro, multiplique separadamente entrada não armazenada, saída, leitura e gravação de cache pelos preços correspondentes. Raciocínio já faz parte da saída. Agrupe depois por conversa de origem, usando uma vez cada linha, inclusive as de subagentes. As divisões por participante e por modelo são visões alternativas, não parcelas a somar entre si.
- Use texto padrão, gravação de 30 min (OpenAI) ou 5 min (Anthropic). A ponte não informa a duração exata. Não se incluem ferramentas, mídia, prioridade, descontos ou outros serviços.
- Com uma chamada, a entrada total inclui o cache. Acima de 272.000 tokens nos GPT tabelados, aplica-se a tarifa longa ao pedido inteiro. Para Haiku 5.5, o limite é 100.000. Em registros com várias chamadas não há tamanhos individuais: adota-se a tarifa curta como referência, o que pode subestimar o custo. Nunca se aplica a tarifa longa à soma de uma conversa.
- A consulta classifica antes da paginação e do arredondamento. Ausência de uma categoria necessária invalida o preço do registro e de cada total que o contém. Zero observado continua sendo zero.

Para atualizar preços, confira as condições do fornecedor, altere a versão e os casos em `tests/activity/test_sql.py`. Execute também `NativeRender.apiCost`, que percorre as telas Android com dados sintéticos.

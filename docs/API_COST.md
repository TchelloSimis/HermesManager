# Custo equivalente de API

O app calcula no celular quanto os tokens registrados custariam pelas tarifas padrão de API. A mesma tabela vale para todo o histórico sincronizado. O saldo da assinatura vem das leituras do plano.

Na versão 1.5.2, o histórico também reconhece GPT-5.6 Luna, Terra e Sol. Entrada, saída e leitura seguem a referência local da ponte Codex de 18/12/2026 (respectivamente 0,20/1,20/0,02; 2/12/0,20; 5/30/0,50 em USD por milhão). Gravação e contexto longo usam como hipótese os mesmos multiplicadores dos GPT-6, não uma cobrança observada.

## Ordenação

Em Automático, cada recorte usa uma única unidade. A primeira escolha é o [percentual estimado da janela](ATTRIBUTION.md) quando todas as parcelas estão disponíveis e o total é válido. Depois vem o equivalente de API se todos os registros tiverem preço. Sem essa cobertura, permanecem os contadores, priorizando a saída. Sem contadores, os registros do assistente continuam disponíveis em Atividade.

Toque na métrica de Atividade ou de Conversas em 5 h para mudar a ordem. As preferências são independentes. Ao escolher custo manualmente, conversas com preço incompleto ficam no fim com **—**, nunca com uma soma parcial ou zero. A ficha permite trocar de métrica sem mudar a lista. O gráfico do dia mantém a unidade escolhida ao filtrar uma hora.

## Referência de preços · 2026-12-20

`android/kotlin/ApiCost.kt` contém a tabela versionada. Fontes: [OpenAI Standard](https://developers.openai.com/api/docs/pricing/), [GPT-6.2 Astra](https://developers.openai.com/api/docs/models/gpt-6.2-astra), [GPT-6.1 Sol](https://developers.openai.com/api/docs/models/gpt-6.1-sol) e [Anthropic](https://platform.claude.com/docs/en/about-claude/pricing). A correspondência é por identificador explícito, não por semelhança. O sufixo `-900k` do seletor Codex do Hermes usa a tarifa do identificador base reconhecido; o tamanho da janela não é o tamanho do pedido. Se a ponte enviar `outro` no lugar do identificador, o app deixa o registro sem preço. Isso pode ocorrer com variantes `-900k` na ponte pública 1.2.0.

- Para cada registro, multiplique separadamente entrada não armazenada, saída, leitura e gravação de cache pelos preços correspondentes. Raciocínio já faz parte da saída. Agrupe depois por conversa de origem, usando uma vez cada linha, inclusive as de subagentes. As divisões por participante e por modelo são visões alternativas, não parcelas a somar entre si.
- Use texto padrão, gravação de 30 min (OpenAI) ou 5 min (Anthropic). A ponte não informa a duração exata. Não se incluem ferramentas, mídia, prioridade, descontos ou outros serviços.
- Com uma chamada, a entrada total inclui o cache. Acima de 272.000 tokens nos GPT tabelados, aplica-se a tarifa longa ao pedido inteiro. Para Haiku 5.5, o limite é 100.000. Em registros com várias chamadas não há tamanhos individuais: adota-se a tarifa curta como referência, o que pode subestimar o custo. Nunca se aplica a tarifa longa à soma de uma conversa.
- O app reúne todas as origens, soma e ordena os valores com a precisão original e só então arredonda a exibição para duas casas decimais. Por isso, a soma dos valores exibidos pode diferir do total por alguns centavos. Ausência de uma categoria necessária invalida o preço do registro e de cada total que o contém. Zero observado continua sendo zero.

Para atualizar preços, confira as condições do fornecedor, altere a versão e os casos em `tests/activity/test_sql.py`. Execute também `NativeRender.apiCost`, que percorre as telas Android com dados sintéticos.

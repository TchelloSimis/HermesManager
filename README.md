# Hermes Manager

**Pontes:** [padrão 1.4.1](bridge/) para instalação do Manager e [Pace 1.5.12](pace/) para integração com o log local do Auto Reset. São variantes distintas, com testes e armazenamento separados.

Acompanhe no Android quanto resta do seu plano e quais conversas e rotinas do [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) mais consomem. Compare o uso por modelo, por subagente ou pelo custo equivalente de API em dólares.

**[Baixar o APK](https://github.com/TchelloSimis/HermesManager/releases/latest)** · [Instalação manual](docs/SETUP.md) · [Privacidade](SECURITY.md)

![Plano semanal e de 5 horas, atividade por hora e custo de uma conversa dividido entre o agente principal e um subagente.](docs/telas.png)

*Dados simulados. Dos US$ 0,21 da análise de laboratório, US$ 0,20 correspondem ao agente principal e US$ 0,01 ao subagente.*

Em **Plano**, acompanhe o saldo semanal. A janela de 5 horas aparece quando o provedor informa um limite válido para ela. Se você escolher essa janela, a chegada dos dados semanais não troca sua seleção enquanto a atualização continua. Amplie a curva com dois dedos e toque em um ponto para comparar a previsão com o seu ritmo habitual.

Toque na previsão semanal para ver quanto deve restar no horário indicado. A barra mostra o saldo da última leitura e marca o ideal para aquela hora. Em **Detalhes**, consulte a amostra, o erro médio por prazo e a última comparação entre previsão e leitura, quando disponíveis.

A aba **Atividade** reúne todas as origens. No [calendário](docs/RELEASE.md), o tom mais intenso marca o maior consumo diário das 13 semanas exibidas. A legenda mostra esse valor. Dias parciais têm contorno pontilhado. Uma renovação entre leituras regulares tem indicação própria. Se faltar a leitura de fechamento do ciclo anterior, o valor do dia indica o mínimo observado. Sem leituras do plano, as cores comparam a quantidade de intervalos de atividade por dia.

Escolha um dia e toque na barra de uma hora para investigar um pico. Abra uma conversa para ver quanto coube a cada participante e quais modelos ele usou.

Em **Totais do período**, o valor em destaque acompanha a métrica da lista. Toque nele para consultar outra métrica sem mudar a ordenação. A média por chamada usa o valor antes do arredondamento. Abra **Tokens de entrada** ou **Tokens de saída** para ver as quantidades exatas.

A entrada total soma os tokens sem cache, os lidos e os gravados em cache. A primeira barra mostra a parcela lida do cache. A segunda mostra quanto da saída foi raciocínio, já incluído no total. Se faltar algum contador necessário, a ficha não calcula a proporção ou a média correspondente.

### Como as conversas são ordenadas

No modo **Automático**, o app usa o [percentual estimado do plano](docs/ATTRIBUTION.md) quando há estimativas para toda a lista. Caso contrário, compara [quanto os mesmos tokens custariam via API](docs/API_COST.md). Se faltar preço ou algum contador necessário, a prioridade passa para os tokens de saída.

Toque no nome da métrica para mudar a ordem. A lista de 5 horas e a aba Atividade guardam escolhas separadas.

### Ajustes

- **Previsões** mostra os prazos já calculados e quando os demais podem começar, se a coleta continuar sem interrupções. Na semana, o Chronos-3 Mini calcula o consumo acumulado de hora em hora até a renovação. A [previsão](docs/FORECASTS.md) combina esses resultados com seu histórico quando há dias comparáveis. Os pesos se ajustam conforme o erro de cada método em cada prazo.
- **Uso do plano** mostra o consumo medido e as [estimativas](docs/ATTRIBUTION.md) de conversas e rotinas em listas separadas. **Sem atribuição** é o que resta do uso medido depois de descontar as estimativas completas de cada lista. A aba **Calibração** mostra o progresso e o que impede uma estimativa, inclusive quando várias tarefas coincidem. Em **Atividade**, a lista, o detalhe, os modelos e os subagentes mostram a parte conhecida da estimativa semanal. Com a Pace 1.5.12, o app mostra estimativas **provisórias** a partir dos tokens e do histórico, inclusive antes da próxima leitura. Se ainda houver registros sem valor, o subtotal indica a cobertura: **até HH:mm** se só falta a próxima leitura ou **parcial** se há lacunas anteriores. Uma renovação de 100% para 0% com leituras próximas não deixa a hora incompleta no calendário.
- **Chronos-3 Mini** executa um teste local do modelo e mostra o tempo de processamento.
- Escolha **Sistema**, **Claro** ou **Escuro** e uma das oito opções de cor. A engrenagem sinaliza novas [versões do aplicativo](docs/UPDATES.md). Você pode desligar a busca automática em **Atualizações**.

## Primeira instalação

Você precisa de Android 11 ou superior, um computador Linux com o Hermes e Tailscale nos dois dispositivos. A ponte roda no computador. Restrinja o acesso a ela ao seu celular.

1. Instale o APK e toque em **Copiar pedido para o Hermes**.
2. Cole o [pedido](docs/AGENTE.md) na conversa com o Hermes do computador. Escolha o modo de uso e aprove a instalação da ponte.
3. Transfira o `pair.json` em privado para o celular. Toque em **Escolher arquivo de vínculo**, selecione o arquivo e sincronize. Apague a cópia depois. **Nunca envie esse arquivo pelo chat.**

A atividade funciona sem assinatura. Para acompanhar o saldo, [informe as leituras do plano](bridge/PROVIDERS.md). No Codex, a entrada é manual. No Claude, você também pode usar a `statusLine` do Claude Code.

Desde a versão 1.7.0, o modelo calcula uma previsão para cada hora até a renovação. Entre horas, a linha e a faixa usam passos de 15 minutos. O Plano separa o fim estimado do risco com uso alto. Com histórico suficiente, o app testa correções da previsão e da faixa em ciclos posteriores antes de aplicá-las.

Já usa o app? Instale o novo APK por cima do anterior para manter o vínculo. A aba **Gateway** avisa quando a ponte precisa de [atualização](docs/UPDATES.md).

[Como compilar](docs/BUILD.md) · [Notas da versão](docs/RELEASE.md) · [Apache 2.0](LICENSE) · [Componentes de terceiros](THIRD_PARTY.md)

Projeto independente, sem vínculo oficial com Nous Research, OpenAI ou Anthropic.

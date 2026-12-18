# Hermes Manager

Veja no Android quais conversas, rotinas e subagentes do [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) consomem mais tokens. Com o histórico do plano, o app estima no próprio celular quanto saldo deve sobrar até a próxima renovação.

**[Baixar o APK](https://github.com/TchelloSimis/HermesManager/releases/latest)** · [Instalação manual](docs/SETUP.md) · [Privacidade](SECURITY.md)

![Saldo de 5 horas e da semana, atividade filtrada por hora e consumo de cada participante de uma conversa. Telas com dados de demonstração.](docs/telas.png)

*Exemplo com dados simulados: os dois subagentes geraram 44% dos tokens de saída. Isso não significa que consumiram 44% da franquia.*

Em **Atividade**, escolha um dia no calendário e toque na barra de uma hora para descobrir quais conversas explicam um pico de uso. Abra uma delas para ver o consumo por participante e por modelo.

Em **Plano**, acompanhe os limites de 5 horas e da semana separadamente. Amplie o gráfico com dois dedos e toque em um ponto para comparar a previsão com seu uso habitual. Os [percentuais por conversa](docs/ATTRIBUTION.md) são estimativas e só aparecem quando há dados suficientes.

## Primeira instalação

Você precisa de Android 11 ou superior, um computador Linux com o Hermes e Tailscale nos dois dispositivos. A ponte roda no computador. Restrinja o acesso a ela ao seu celular.

1. Instale o APK e toque em **Copiar pedido para o Hermes**.
2. Cole o [pedido](docs/AGENTE.md) na conversa com o Hermes do computador. Escolha o modo de uso e aprove a instalação da ponte.
3. Transfira o `pair.json` em privado para o celular. Toque em **Escolher arquivo de vínculo**, selecione o arquivo e sincronize. Apague a cópia depois. **Nunca envie esse arquivo pelo chat.**

A atividade funciona sem assinatura. Para acompanhar o saldo, [informe as leituras do plano](bridge/PROVIDERS.md). No Codex, a entrada é manual. No Claude, você também pode usar a `statusLine` do Claude Code.

Já usa o app? Instale o novo APK por cima do anterior para manter o vínculo. A aba **Gateway** avisa quando a ponte precisa de [atualização](docs/UPDATES.md).

[Como compilar](docs/BUILD.md) · [Notas da versão](docs/RELEASE.md) · [Apache 2.0](LICENSE) · [Componentes de terceiros](THIRD_PARTY.md)

Projeto independente, sem vínculo oficial com Nous Research, OpenAI ou Anthropic.

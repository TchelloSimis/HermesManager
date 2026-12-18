# Hermes Manager

[![CI](https://github.com/TchelloSimis/HermesManager/actions/workflows/delivery.yml/badge.svg?branch=main)](https://github.com/TchelloSimis/HermesManager/actions/workflows/delivery.yml) · [Baixar a última versão](https://github.com/TchelloSimis/HermesManager/releases/latest) · [Apache 2.0](LICENSE)

Acompanhe no Android quais conversas, rotinas e modelos do [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) consomem mais recursos. Consulte quanto resta nas janelas de 5 horas e semanal e veja se o saldo pode durar até a próxima renovação. A ponte roda no seu computador, sem servidor central do Manager.

![Plano semanal, atividade por hora e configuração da ponte com dados de demonstração](docs/telas.png)

*Telas renderizadas com dados sintéticos. O Hermes Manager é um projeto independente, sem vínculo oficial com Nous Research, OpenAI ou Anthropic.*

## Instalação rápida

Você precisa de Android 11+, um computador Linux com o Hermes e Tailscale nos dois dispositivos. Restrinja o acesso à ponte ao seu telefone.

1. [Baixe o APK](https://github.com/TchelloSimis/HermesManager/releases/latest) e instale no celular. Não é preciso baixar o ZIP à mão.
2. Toque em **Copiar pedido para o Hermes** e cole na conversa com o seu agente. Escolha o plano e aprove a instalação no computador.
3. Quando a ponte estiver pronta, transfira o `pair.json` em privado. Toque em **Escolher arquivo de vínculo**, sincronize e apague a cópia. Nunca envie o convite pelo chat.

## Pedido para o Hermes

> Configure a ponte do Hermes Manager neste computador. Em https://github.com/TchelloSimis/HermesManager/releases/latest baixe o ZIP de fontes HermesManager-X.Y.Z-sources.zip e SHA256SUMS da mesma release estável (substitua X.Y.Z pela versão, sem o v). Confira o SHA-256 do ZIP antes de extraí-lo com segurança em uma pasta privada nova. Se algo não conferir, pare. Verifique o manifesto interno e siga AGENTS.md. Pergunte qual plano uso e espere minha aprovação antes de instalar ou iniciar serviços. Se já houver uma ponte, preserve os dados e o vínculo. Não envie pair.json nem segredos pelo chat. Oriente o vínculo e confira a primeira sincronização.

Se o agente não tiver acesso ao GitHub, entregue o arquivo `HermesManager-…-sources.zip` verificado ou indique o caminho da pasta extraída. O arquivo automático “Source code” do GitHub não é o kit de instalação.

**Outras opções:** [Instalação e vínculo](docs/SETUP.md) · [Configuração assistida pelo seu agente](docs/AGENTE.md) · [Dados e segurança](SECURITY.md) · [Como compilar](docs/BUILD.md)

| O que quero ver | Modo na ponte | Fonte |
| --- | --- | --- |
| Conversas, rotinas, modelos e contadores | `none` | Banco local do Hermes. Não precisa de uma assinatura. |
| Limites do Claude e atividade | `anthropic` | Janelas `five_hour` e `seven_day` do Claude Code quando disponíveis, ou leitura manual. |
| Limites do ChatGPT e atividade | `codex` | Leitura manual na ponte pública. |

O modo é definido **no computador**, para que o celular não confunda assinaturas nem tente descobrir credenciais. Ele não troca o modelo do agente. Não cole tokens de acesso no aplicativo. Veja [como informar as leituras](bridge/PROVIDERS.md).

### Como interpretar a tela

- **Plano:** toque em **5 horas** ou **Semana** para trocar de janela quando ambas estiverem disponíveis. Cada uma tem saldo e renovação próprios. A primeira medição é um saldo, não consumo desde a instalação. A linha ideal representa uso uniforme até a renovação. As curvas de uso habitual e previsão precisam de histórico e ficam indisponíveis se faltarem observações comparáveis. A projeção é experimental.
- **Gráficos:** amplie com dois dedos e arraste para percorrer o tempo. Toque para inspecionar e dê dois toques para voltar à escala completa. O [Habitual](docs/FIVE_HOUR.md) é uma referência independente da previsão. O app [compara previsões com leituras posteriores](docs/SHORT_ACCURACY.md) e trata [renovações antecipadas](docs/RESETS.md) sem somá-las como consumo.
- **Atividade:** escolha o dia pelo calendário ou toque na data entre as setas. Toque numa barra para filtrar a hora e outra vez para limpar. Deslize na lista para trocar de agrupamento.
- **Conversas:** os [percentuais estimados](docs/ATTRIBUTION.md) referem-se à franquia indicada, não à participação nos tokens. Abra uma conversa para comparar principal, subagentes identificados e modelos. Esses recortes não se somam. Sem atribuição, o app mantém os contadores disponíveis.
- **Gateway:** a consulta de estado depende da instalação do Gateway. Controle remoto é opcional e vem desligado. Não é necessário para sincronizar.

### Versões

O app pode [avisar em Ajustes](docs/UPDATES.md) quando o GitHub publicar uma versão estável mais recente. A consulta de releases não usa o convite nem a conta do agente. Na aba **Gateway**, o app avisa se a ponte do computador precisa de atualização. Não há download ou instalação automática.

### Conteúdo

`android/` contém o cliente nativo em Kotlin; `bridge/`, o código da ponte e testes locais. O pacote de fontes não inclui dados de uso, arquivos de pareamento, assinaturas privadas nem pesos. O app usa o identificador técnico histórico `br.com.tchello.pace` para manter a continuidade de atualizações.

Veja [notas da versão](docs/RELEASE.md) e [componentes de terceiros](THIRD_PARTY.md). O código do projeto está sob a [licença Apache 2.0](LICENSE). Consulte também [como funciona a publicação](docs/DELIVERY.md).

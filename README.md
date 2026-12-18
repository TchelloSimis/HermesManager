# Hermes Manager

[![CI](https://github.com/TchelloSimis/HermesManager/actions/workflows/delivery.yml/badge.svg?branch=main)](https://github.com/TchelloSimis/HermesManager/actions/workflows/delivery.yml) · [Baixar a última versão](https://github.com/TchelloSimis/HermesManager/releases/latest) · [Apache 2.0](LICENSE)

Acompanhe no Android quais conversas, rotinas e modelos do [Hermes Agent](https://hermes-agent.nousresearch.com/docs/) consomem mais recursos. Consulte o saldo semanal e veja se o ritmo de uso cabe até a próxima renovação. A ponte roda no seu computador, sem servidor central do Manager.

![Plano semanal, atividade por hora e configuração da ponte com dados de demonstração](docs/telas.png)

*Telas renderizadas com dados sintéticos. O Hermes Manager é um projeto independente, sem vínculo oficial com Nous Research, OpenAI ou Anthropic.*

## Instalação rápida

Você precisa de Android 11+, um computador Linux com o Hermes e Tailscale nos dois dispositivos. Restrinja o acesso à ponte ao seu telefone.

1. Nos [arquivos da release](https://github.com/TchelloSimis/HermesManager/releases/latest), baixe o **APK** no Android e o **`HermesManager-…-sources.zip`** no computador. Use o arquivo com esse nome, não o arquivo automático “Source code” do GitHub.
2. Confira os hashes em `SHA256SUMS` da release. Instale o APK e envie o ZIP ao seu próprio Hermes.
3. Após o agente confirmar que a ponte está pronta, transfira o `pair.json` em privado, abra-o no aplicativo e apague a cópia. Nunca envie esse convite no chat.

## Peça ao seu Hermes

Envie o **ZIP de fontes** desta versão ao Hermes que roda no computador ou indique o caminho da pasta extraída. Escreva:

> Configure a ponte do Hermes Manager pra mim seguindo o AGENTS.md do pacote. Pergunte antes de instalar e não envie o convite no chat.

Você também pode copiar o pedido na tela inicial do app. Não anexe o APK no lugar dos fontes nem use o `pair.json` como entrada para o agente. Escolha seu provedor quando ele perguntar. O convite fica no computador para você transferir em privado. [Ver o passo a passo assistido](docs/AGENTE.md).

**Outras opções:** [Instalação e vínculo](docs/SETUP.md) · [Configuração assistida pelo seu agente](docs/AGENTE.md) · [Dados e segurança](SECURITY.md) · [Como compilar](docs/BUILD.md)

| O que quero ver | Modo na ponte | Fonte |
| --- | --- | --- |
| Conversas, rotinas, modelos e contadores | `none` | Banco local do Hermes. Não precisa de uma assinatura. |
| Limite semanal do Claude e atividade | `anthropic` | Janela `seven_day` do Claude Code quando disponível, ou leitura manual. |
| Limite semanal do ChatGPT e atividade | `codex` | Leitura manual na ponte pública. |

O modo é definido **no computador**, para que o celular não confunda assinaturas nem tente descobrir credenciais. Ele não troca o modelo do agente. Não cole tokens de acesso no aplicativo. Veja [como informar as leituras](bridge/PROVIDERS.md).

### Como interpretar a tela

- **Plano:** a primeira medição é um saldo, não consumo desde a instalação. A linha ideal representa uso uniforme até a renovação. As curvas de uso habitual e previsão precisam de histórico e ficam indisponíveis se faltarem observações comparáveis. A projeção é experimental.
- **Atividade:** toque em um dia, selecione a métrica e toque em uma hora para filtrar a lista. Abra uma sessão para ver os totais e consultar seus intervalos. Subagentes com vínculo confirmado entram na conta da conversa ou rotina de origem. Não some o ranking por conversa ao ranking por modelo: são recortes da mesma atividade.
- **Limites:** no Claude, a ponte calibra o custo relativo de cada modelo com o consumo semanal observado. A variação da conta inteira inclui outros clientes. Não equivale à participação de cada conversa. Um percentual por sessão só existe quando a fonte dá suporte à atribuição. Tokens, uso de API, saldo da assinatura e cache são grandezas diferentes. Um dado ausente não representa zero.
- **Gateway:** a consulta de estado depende da instalação do Gateway. Controle remoto é opcional e vem desligado. Não é necessário para sincronizar.

### Versões

O app pode [avisar em Ajustes](docs/UPDATES.md) quando o GitHub publicar uma versão estável mais recente. A consulta de releases não usa o convite nem a conta do agente. Não há download ou instalação automática.

### Conteúdo

`android/` contém o cliente nativo; `bridge/`, o código da ponte e testes locais. O pacote de fontes não inclui dados de uso, arquivos de pareamento, assinaturas privadas nem pesos. O app usa o identificador técnico histórico `br.com.tchello.pace` para manter a continuidade de atualizações.

Veja [notas da versão](docs/RELEASE.md) e [componentes de terceiros](THIRD_PARTY.md). O código do projeto está sob a [licença Apache 2.0](LICENSE). Consulte também [como funciona a publicação](docs/DELIVERY.md).
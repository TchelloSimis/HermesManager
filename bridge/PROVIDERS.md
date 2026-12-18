# Plano de 5 horas, semana e atividade do Hermes

Escolha **um** modo no `setup` de `manager.py`:

| `--provider` | Atividade local | Leitura do plano |
| --- | --- | --- |
| `none` | Sim | Desligada |
| `codex` | Sim | Manual |
| `anthropic` | Sim | Manual ou `statusLine` do Claude Code |

Não é necessário instalar um observador nem autorizar acesso à conta. A ponte não consulta provedores. Para trocar de conta, plano, diretório do Hermes ou opção de títulos, crie outro estado e faça novo vínculo. Não copie chaves, convites ou bancos. A ponte não tem como verificar se duas leituras são da mesma conta: envie apenas as da assinatura escolhida.

## Quando os dados aparecem

Inicie `serve`, vincule o aparelho e faça a primeira sincronização como proprietário. Ela cria o marco e retorna uma imagem vazia. A partir **do segundo seguinte**, a ponte aceita leituras. Faça nova atividade no Hermes. Aguarde a coleta local (normalmente a cada cinco minutos) e sincronize outra vez. Uma leitura posterior à última coleta fica para a próxima imagem; não altera a data da coleta. Se necessário, use `manager.py --state "$ESTADO" doctor`: as idades de **semana** e **5 h** aparecem separadas. Em `report`, `plan_sample` indica a presença de uma leitura semanal e `five_hour_sample` indica uma leitura da janela curta ainda não renovada. Não são garantias de atualização recente nem de entrega ao celular.

Nos exemplos, execute da raiz do projeto, com `ESTADO` apontando para o mesmo diretório privado absoluto usado no `setup`. Use o Python do ambiente da ponte. Não execute como administrador.

## Entrada manual

Informe o percentual **usado** (0 a 100, ponto decimal) e, em `RESET`, a data e hora reais de renovação em ISO 8601 com fuso (`AAAA-MM-DDThh:mm:ss±hh:mm` ou UTC com `Z`). Use **uma** das linhas, conforme a instalação:

```sh
python3 -IB bridge/plan.py --state "$ESTADO" --provider codex --source manual --used 12.5 --reset "$RESET"
python3 -IB bridge/plan.py --state "$ESTADO" --provider anthropic --source manual --used 12.5 --reset "$RESET"
```

O padrão é semanal (`--window 7d`): a renovação deve estar no futuro, no máximo sete dias à frente. Para registrar a **franquia de 5 horas**, use o percentual e a renovação próprios dela. Exemplo para Codex (troque `codex` por `anthropic` se for o provedor configurado):

```sh
python3 -IB bridge/plan.py --state "$ESTADO" --provider codex --source manual --window 5h --used 8.25 --reset "$RESET_5H"
```

Não informe saldo restante nem custo de API. A ponte usa o instante de recebimento em segundos Unix. Na mesma janela e no mesmo segundo, vale a última leitura. A renovação da janela curta deve ocorrer nos próximos 18.000 segundos, e a última coleta válida (ou o marco inicial) não pode ter mais de 15 minutos. Se a coleta estiver atrasada, aguarde a retomada e envie uma leitura atual, não uma cópia antiga.

## Claude Code: leitura por `statusLine`

O [contrato oficial](https://code.claude.com/docs/en/statusline#available-data) prevê um documento JSON na entrada padrão do comando. A ponte lê `rate_limits.seven_day` e `rate_limits.five_hour` de forma independente, sem `--window`. De cada uma usa somente `used_percentage` (número finito de 0 a 100) e `resets_at` (segundos Unix inteiros). Não usa o custo, a janela de contexto, limites de gasto nem o modelo para calcular percentuais.

Com consentimento, use como comando de `statusLine` (substitua os caminhos absolutos):

```sh
/caminho/python3 -IB /caminho/bridge/plan.py --state /caminho/estado --provider anthropic --source claude-statusline
```

Para gerar a sugestão sem alterar configurações, use `python3 -IB bridge/plan.py --state "$ESTADO" --provider anthropic --suggest`. A sugestão inclui `--display`: mostra o uso semanal ou um aviso de indisponibilidade, que não comprova gravação. Sem `--display`, o comando é silencioso no sucesso e **não desenha uma linha de status**. Se já houver uma, preserve o comando existente. Uma opção em um script Bash local é compartilhar o mesmo fluxo, sem arquivo intermediário:

```bash
tee >(/caminho/python3 -IB /caminho/bridge/plan.py --state /caminho/estado --provider anthropic --source claude-statusline) | /caminho/linha-existente
```

Só use uma linha existente de confiança: ela também recebe todo o documento. Não salve ou registre o JSON. A entrada da ponte é limitada a 256 KiB. Sem `--display`, saída `0` indica gravação de pelo menos uma janela; `2` indica recusa. Uma janela ausente ou inválida não apaga a anterior, não cria zero e não impede a outra leitura válida. `0%` informado é uma medição válida. Se vier só a janela curta, `--display` ainda mostra “semana indisponível”. Os indicadores de leitura do plano em `doctor` e `status` continuam semanais.

## Série de 5 horas no protocolo V2

`five_hour` é uma extensão opcional **apenas na página de offset 0**, mesmo quando `total=0`. Traz trios `[t, used_percentage, resets_at]` em ordem crescente de `t`, com `epoch < t <= collected` e `t < resets_at <= t + 18000`. A ponte envia a medição mais recente de cada intervalo UTC de cinco minutos (`t // 300`), limitada aos últimos 70 dias e aos 20.160 intervalos mais recentes. Uma nova leitura depois de `collected` não substitui a já coletada até a próxima coleta. Sem amostras elegíveis ou no modo `none`, não há chave. A extensão não aparece em `unchanged`, não muda `sizes`, `total`, o cursor nem o alinhamento de `actors` com `ledger`. Uma correção invalida a geração para novas consultas, sem reescrever páginas já congeladas.

O saldo curto é `100 − used_percentage` **da própria franquia**. Essa série fica separada de `samples` e não participa da calibração semanal, da estimativa de saldo semanal nem do percentual semanal por conversa ou subagente.

Na sincronização da ponte, `short_pp` é opcional e acompanha `ledger` linha por linha, inclusive nas páginas vazias de uma imagem com atribuições. Não é um sétimo fluxo. Cada valor não nulo é uma estimativa em pontos do **limite de 5 h**, nunca a coluna semanal `pp`. Uma imagem sem a extensão deixa essa medida indisponível. Não some modelos com participantes nem o curto com o semanal. Veja [atribuição](../docs/ATTRIBUTION.md) e [fronteiras de renovação](../docs/RESETS.md).

## Claude: quando a ponte pode atribuir pontos por modelo

**Importar o saldo não ativa uma assinatura.** A `statusLine` é um termômetro da conta inteira. Nenhuma chamada do Claude Code, do navegador, de outro perfil ou de outro aplicativo é lançada no Hermes por causa dela. O modo `anthropic` já inclui o estimador; é possível usá-lo só para ver atividade e saldo, sem declarar nada.

A evidência automática é uma linha compatível de `session_model_usage` com `billing_provider=anthropic` e `billing_mode=subscription_included`, sem sinal de cobrança ou rota incompatível. A versão examinada do Hermes (`agent/usage_pricing.py`, `agent/turn_usage.py` e `persistence/sqlite/conversation/_store/usage.py`) pode registrar `estimated` com preço público e deixar o modo vazio mesmo no uso por assinatura. O custo estimado **não prova** cobrança nem cobertura. A tabela `sessions` pode refletir a última rota e não basta, mesmo que o modelo seja Claude.

### Opção do proprietário, nunca automática

Depois do `setup` ou `apply`, **antes da primeira sincronização**, o agente deve perguntar separadamente: “Você confirma que todas as chamadas Anthropic diretas deste perfil, inclusive as de auxiliares e delegados, usam exclusivamente esta assinatura, sem chave de API paga, cobrança extra nem troca de conta?”. Só com resposta afirmativa e verificável pelo proprietário, execute no ambiente da ponte:

```sh
python3 -IB bridge/estimates.py --state "$ESTADO" --confirm-native-subscription
```

No kit instalado por `agent_setup.py`, use os caminhos da instalação em vez da pasta extraída:

```sh
APP="$HOME/.local/share/hermes-manager"
"$APP/venv/bin/python" -IB "$APP/app/bridge/estimates.py" \
  --state "$HOME/.local/state/hermes-manager" --confirm-native-subscription
```

O comando só registra uma declaração local. Não lê nem altera autenticação, não configura o Claude Code, não importa histórico e não inicia a coleta. A mesma escolha pode ser repetida antes do marco. Opções diferentes, estado inseguro, outro provedor ou marco já criado resultam em recusa (código 2). Se as condições mudarem, pare de usar esse estado e faça novo vínculo com outro estado. **Se houver dúvida, não declare.**

A declaração cobre apenas o modo nulo ou vazio de rota identificada pelo Hermes como `anthropic`, com origem e tarefa reconhecidas, modelo tabelado, coluna de cobrança disponível sem cobrança registrada e URL HTTPS exata `api.anthropic.com` na raiz ou em `/v1` (barra final opcional). Não vale para modo `api_key`, gateway personalizado, revendedor, URL ausente, cobrança real, esquema insuficiente, sessão sem detalhamento ou rota contraditória. A URL é comparada dentro do SQLite e não é copiada. Se API e assinatura forem indistinguíveis no banco, uma declaração incorreta pode produzir atribuições incorretas. Não há verificação de credenciais.

### Pesos, cache e variantes

Base: [preços Standard da Anthropic](https://platform.claude.com/docs/en/about-claude/pricing), [identificadores](https://platform.claude.com/docs/en/about-claude/models/overview) e [datas de versões](https://platform.claude.com/docs/en/about-claude/model-deprecations), consultados em 18/12/2026. Valores por milhão de tokens, **pesos relativos**, não o preço do plano nem uma conversão oficial da franquia.

| Claude | Entrada sem cache | Saída | Leitura | Escrita 5 min | Escrita 1 h |
|---|---:|---:|---:|---:|---:|
| Fable / Mythos 5.2 | 8 | 40 | 0,20 | 10 | 16 |
| Fable / Mythos 5.1 | 10 | 50 | 0,25 | 12,50 | 20 |
| Fable / Mythos 5 | 10 | 50 | 1 | 12,50 | 20 |
| Opus 5.5 | 4 | 20 | 0,20 | 5 | 8 |
| Sonnet 5.5 | 2 | 10 | 0,10 | 2,50 | 4 |
| Haiku 5.5 até 100 mil | 0,10 | 0,50 | 0,01 | 0,125 | 0,20 |
| Haiku 5.5 acima de 100 mil | 0,50 | 2,50 | 0,05 | 0,625 | 1 |
| Opus 5, 4.8, 4.7, 4.6 e 4.5 | 5 | 25 | 0,50 | 6,25 | 10 |
| Opus 4.1 e 4 | 15 | 75 | 1,50 | 18,75 | 30 |
| Sonnet 5 | 2 | 10 | 0,20 | 2,50 | 4 |
| Sonnet 4.6, 4.5 e 4 | 3 | 15 | 0,30 | 3,75 | 6 |
| Haiku 4.5 | 1 | 5 | 0,10 | 1,25 | 2 |

O catálogo aceita IDs como `claude-opus-5-5`, grafia local `claude-opus-5.5`, prefixo opcional `anthropic/` e os aliases `4-0` e `4.0` de Opus e Sonnet 4. Datas aceitas: Opus e Sonnet 4 `20250514`, Opus 4.1 `20250805`, Sonnet 4.5 `20250929`, Haiku 4.5 `20251001`, Opus 4.5 `20251101`. Registros antigos não significam disponibilidade atual. Nenhum preço por semelhança, data arbitrária, `latest` ou sufixo de velocidade. A validação antecede a abreviação do nome para exibição. Não se modelam Fast, Batch, região, serviços de ferramentas ou mudanças de tarifa invisíveis ao ledger.

Em `normalize_usage` do Hermes, `input_tokens` Anthropic já exclui leitura e escrita; `reasoning_tokens` faz parte da saída. Não subtraia o cache novamente nem some raciocínio duas vezes. Na Haiku 5.5, a faixa é por chamada e inclui leitura e escrita no tamanho do prompt; acumulados acima do limiar com várias chamadas são recusados. A rota gravada não informa o TTL da escrita. **Por padrão, qualquer escrita impede o cálculo naquele bloco.** Se o dono souber que todas as escritas seguem um único TTL, acrescente `--cache-write-ttl 5m` ou `--cache-write-ttl 1h` ao mesmo comando inicial. Essa opção também pode ser usada sozinha e não declara assinatura. Trocar 5 min por 1 h aumenta o peso da escrita em 60%; se houver mistura ou mudança de TTL, a calibração global pode esconder distorções por modelo.

### Como ler a estimativa

1. Faça leituras semanais da mesma conta a cada **15 min ou menos**, com o mesmo instante de renovação. A ponte monta blocos disjuntos de aproximadamente uma hora `(início, fim]`. Uma lacuna interrompe o bloco. Renovação diferente, queda de uso, leitura inválida ou 100% interrompem também a calibração. Não há projeção com leitura vencida ou antiga. Só entram os últimos 90 dias posteriores ao marco.
2. A unidade aditiva é o delta de rota no `ledger`, antes de agrupar subagentes na conversa principal. Não somamos os totais de sessão, o arquivo de mensagens ou os detalhes de novo. Intervalos que cruzam blocos, contadores insuficientes, atividade local sem rota correspondente e conflitos invalidam blocos. Uma rota comprovadamente de outro provedor não recebe pontos.
3. Para cada bloco, `x` soma os pesos das rotas; `y` é a mudança em pontos percentuais do **uso semanal**. Ajustamos `a = Σ(x·y)/Σ(x²)` sem intercepto nos últimos 48 blocos de treino válidos, com pelo menos seis ativos e 6 pontos. Cada previsão é feita **antes** de incorporar o bloco. Na janela das últimas seis verificações, exigem-se pelo menos três com atividade, 2 pontos observados, erro absoluto médio de até 1 ponto, melhora sobre prever zero e erro mais recente de até 1,5 ponto. Saltos sem atividade contam contra a validação. Depois do treino inicial, erro acima de 1 ponto não realimenta o ajuste.
4. Só após validação, `pp = a × peso da linha`. Não dividimos a variação observada entre modelos. A soma pode diferir da leitura geral. Exemplo sintético: escala 1, 125 mil tokens de entrada Opus 5.5 e 250 mil Sonnet 5.5 após a última leitura dão 0,5 ponto cada. Com 13,5% usados, o saldo projetado é 85,5%. O bloco medido precisa concordar dentro de 1 ponto; não projetamos além da capacidade nem atravessamos a leitura com um acumulado. Incrementos abaixo de 1 ponto podem ser conservados em leituras repetidas; trata-se de hipótese de arredondamento. Uma mudança no medidor ancora o saldo novamente.

Não há como separar uso externo simultâneo que coincida sistematicamente com o Hermes. Prefira calibrar sem uso paralelo de outros clientes. Correções tardias podem mudar o histórico na próxima coleta, nunca as páginas de uma imagem já congelada. Leituras esparsas, tempo insuficiente ou dados ambíguos podem manter o percentual por modelo indisponível mesmo com saldo visível.

Contrato V2: em todas as imagens novas de `anthropic`, `pace2.cost_model="claude-v1"`. Estados exatos: `coletando`, `validando`, `calibrado`, `divergência`, `dados parciais`. Sem eventos de tentativa da ponte pública, `attempts=0` e `observed=0`: as leituras semanais estão em `samples`. `estimate` é saldo projetado, não uso; sem projeção, `null` e `estimated_at=0`. `ledger.pp` só pode aparecer para `origin="assinatura"`; pontos históricos validados podem coexistir com saldo atual sem projeção. `none` e `codex` não recebem esta versão nem este cálculo.

## Escopo e privacidade

- A fonte é apenas `state.db` do diretório principal do Hermes selecionado, aberto para leitura. Quando há coluna `profile_name`, use uma base exclusiva de `default`. Não há descoberta de outros perfis. O nome público é `principal`.
- Usam-se contadores de `sessions` e, quando disponíveis, de `session_model_usage`, sem somar duas vezes o total principal. Mensagens do assistente são contadas por horário e sessão, sem ler seus textos. Um contador ausente não vira zero. Para sessões já abertas no marco, a primeira observação cumulativa serve de base, não de consumo retroativo. Intervalos sem hora certa não ganham hora fictícia.
- A atividade cobre o perfil, inclusive outros modelos. A leitura semanal é geral e pode incluir uso fora do Hermes. A atribuição opcional descrita acima é local, não um extrato do provedor.
- IDs de sessão são pseudônimos locais por instalação. Só famílias reconhecidas de modelos são publicadas. Títulos e nomes de rotinas ficam desligados por padrão. `--titles` permite títulos salvos de sessões iniciadas e observadas na janela. Há filtros para dados sensíveis, mas títulos livres ainda podem revelar assuntos pessoais.
- A coleta remove histórico fora da janela de 90 dias (70 para a série de 5 horas) e anterior ou igual ao marco. A importação também expira amostras antigas da janela recebida. O vínculo e as configurações persistem. Proteja o diretório inteiro e seus backups. O controle do Gateway é opcional, desativado por padrão e separado da sincronização.

## Interface local e testes

Antes de iniciar workers, um único estado por processo: `bridge.configure(state: Path, hermes_home: Path, provider: str, titles: bool=False)` com caminhos absolutos, depois `bridge.init()`. `pace.db` vincula `pace_meta.provider` ao modo e registra a versão do formato, a impressão do caminho de origem e a opção de títulos. `plan.py` valida o próprio banco sem depender de `manager.json`. O proprietário inicia o marco com `sync` assinado, `job=v2-start`. `bridge.collect(bridge.sources())` atualiza a imagem v2; `pace2.provider` acompanha todas as páginas. As respostas de controle, como `unchanged`, não são imagens.

O pacote inclui `estimates.py` ao lado dos demais módulos. Com Python 3.11+, `cryptography` e OpenSSL com TLS 1.3, em Linux:

```sh
python3 -B -m unittest discover -s bridge
```

Os testes usam diretórios temporários, bancos sintéticos, certificados efêmeros e conexões de loopback. Não exigem instalação do Hermes, contas, provedores, Tailscale nem systemd ativo.

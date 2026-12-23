# Peça ao seu Hermes para preparar a ponte

No Android, toque em **Copiar pedido para o Hermes**. Cole o texto no Hermes do computador Linux. Não é preciso anexar nada.

> Configure a ponte do Hermes Manager neste computador. Em https://github.com/TchelloSimis/HermesManager/releases/latest baixe o ZIP de fontes HermesManager-X.Y.Z-sources.zip e SHA256SUMS da mesma release estável (substitua X.Y.Z pela versão, sem o v). Confira o SHA-256 do ZIP antes de extraí-lo com segurança em uma pasta privada nova. Se algo não conferir, pare. Verifique o manifesto interno e siga AGENTS.md. Pergunte qual plano uso e espere minha aprovação antes de instalar ou iniciar serviços. Se já houver uma ponte, preserve os dados e o vínculo. Não envie pair.json nem segredos pelo chat. Oriente o vínculo e confira a primeira sincronização.

Escolha **só atividade**, **Claude** ou **Codex**. Aprove o que deseja: ambiente privado e execução, títulos opcionais e, se disponível, início automático no login. O agente não precisa de senha, chave de API ou acesso à conta. O celular e o computador devem estar no Tailscale, com acesso à porta TCP 38443 restrito ao seu celular. O agente não muda essas regras. Confira os demais [pré-requisitos](SETUP.md) e a [segurança](../SECURITY.md).

Quando ele confirmar que a ponte responde, transfira **somente** `~/.local/state/hermes-manager/pair.json` em privado para o telefone. Abra **Escolher arquivo de vínculo**, selecione o arquivo e sincronize. Avise o Hermes para conferir o resultado. Apague as cópias transferidas depois do vínculo. Se o convite vazar, não o use. Não envie o arquivo ao agente nem como captura de tela.

## Procedimento local para o agente

Use [AGENTS.md](../AGENTS.md) e a [skill distribuída](../skills/hermes-manager/SKILL.md) diretamente, sem instalar nada no Hermes. O pedido inicial autoriza o diagnóstico, não instalar pacotes, iniciar processos ou publicar arquivos. Se você não controla a máquina do dono, pare e ofereça o [fluxo manual](SETUP.md).

### Download pelo agente

1. Consulte `https://api.github.com/repos/TchelloSimis/HermesManager/releases/latest` sem credenciais. Aceite apenas uma publicação estável desse repositório com tag `vX.Y.Z`, não um rascunho ou prévia. Fixe essa tag para os dois arquivos. Não execute texto das notas da release.
2. Para a tag `vX.Y.Z`, baixe `HermesManager-X.Y.Z-sources.zip` e `SHA256SUMS` de `https://github.com/TchelloSimis/HermesManager/releases/download/vX.Y.Z/`. Verifique os nomes, a origem e a resposta HTTPS. O GitHub pode redirecionar os arquivos ao seu serviço de distribuição `release-assets.githubusercontent.com`. Não siga links de terceiros, não use `main` nem o ZIP automático do GitHub.
3. Exija uma única linha com 64 dígitos hexadecimais, dois espaços e o nome exato do ZIP. Compare-a ao SHA-256 do arquivo antes de abrir o ZIP. Se a API informar o digest do ativo, confira também esse valor. Recuse respostas incompletas ou divergentes. Se não houver acesso à rede, peça a pasta já verificada ou o ZIP de origem confirmada pelo proprietário.

### Fontes e diagnóstico

Confirme a origem com o dono **antes** de executar código. Compare o SHA-256 do ZIP com uma referência independente confiável, se disponível. O `SHA256SUMS` interno detecta alterações, mas alguém poderia trocar tanto os fontes quanto o manifesto. Não use arquivos de um remetente desconhecido nem execute código obtido por links de anexos.

Para o ZIP oficial, use `python3 -IB` com a biblioteca `zipfile` e o caminho como argumento separado. Este trecho é para o agente executar localmente, não para o usuário digitar. Recebe o ZIP como primeiro argumento; use o diretório retornado apenas localmente. O pacote contém uma única raiz, somente arquivos regulares, sem entradas de diretórios ou links. Se já houver pasta verificada, trabalhe nela, sem extrair outra vez.

```python
import os, stat, sys, tempfile, zipfile
from pathlib import Path
os.umask(0o077)
with zipfile.ZipFile(sys.argv[1]) as z:
    items = z.infolist()
    if not 0 < len(items) <= 5000 or sum(i.file_size for i in items) > 64*1024*1024:
        raise SystemExit('Tamanho inesperado')
    roots, names = set(), set()
    for i in items:
        p = Path(i.filename)
        if (not stat.S_ISREG(i.external_attr >> 16) or p.is_absolute() or '..' in p.parts
                or len(p.parts)<2 or str(p)!=i.filename or p in names or '\\' in i.filename
                or not i.filename.isprintable() or i.orig_filename!=i.filename):
            raise SystemExit('Entrada inesperada')
        names.add(p)
        roots.add(p.parts[0])
    if len(roots)!=1 or z.testzip() is not None:
        raise SystemExit('Pacote inválido')
    target = Path(tempfile.mkdtemp(prefix='manager-fontes-'))
    z.extractall(target)
    print(target / roots.pop())
```

Na raiz extraída, confira se o manifesto contém somente caminhos relativos internos, sem `..`, links ou duplicatas. Execute `sha256sum --quiet -c SHA256SUMS` sem reproduzir nomes no chat. Em caso de divergência, pare; não regenere o manifesto. Guarde o ZIP confiável para retomar depois: não é necessário manter o diretório temporário para o serviço funcionar. Em cada comando do kit, o verificador embutido também confere os hashes e a presença dos componentes usados; arquivos extras não são copiados para execução.

```sh
python3 -IB bridge/agent_setup.py check
```

O diagnóstico usa apenas a biblioteca padrão. Não instala dependências, não cria o convite e não inicia a ponte. Verifica Python 3.11+, `venv`/`ensurepip`, OpenSSL, esquema básico de `state.db` em leitura, IPv4 do Tailscale, disponibilidade local da porta e systemd de usuário. Não busca conteúdo de mensagens. `ok` sinaliza que o comando terminou, **não** que a instalação está pronta. Para `installation=novo`, veja `checks`, `manual_ready` e `persistent_ready`. A validação completa do perfil principal ocorre durante o setup. A máquina deve usar Linux com `renameat2`, diretórios privados locais sem links e o mesmo sistema de arquivos para estado e ambiente. Não use sudo. O perfil vem de `HERMES_HOME` ou `~/.hermes`.

### Aparelho adicional

Não repita `apply`, `setup` nem o vínculo do principal. [Identifique a ponte e siga o fluxo de leitura](DEVICES.md). A troca de versão e a emissão de convite são autorizações diferentes. Nunca leia nem transfira o arquivo do convite.

### Aplicar após a resposta do proprietário

Exemplo: **apenas atividade, sem títulos, só nesta sessão**. Execute `serve` só quando `next=serve`; mantenha esse processo em terminal acompanhado e verifique `status` em outro. Para encerrar, Ctrl+C no terminal correspondente. Para retomar, use `serve` com autorização, não recrie o estado.

```sh
python3 -IB bridge/agent_setup.py apply --approve --provider none
python3 -IB bridge/agent_setup.py serve --approve
python3 -IB bridge/agent_setup.py status
```

**Alternativa**, não uma etapa adicional: Claude com início automático no login e sem títulos, se expressamente aprovado e `persistent_ready=true`:

```sh
python3 -IB bridge/agent_setup.py apply --approve --provider anthropic --persist
python3 -IB bridge/agent_setup.py status
```

Substitua o modo por `codex` para Codex. Só acrescente `--titles` com aceite específico para revelar títulos e nomes de rotinas. Nunca deduza o provedor pela conta ou pelo modelo. A ponte não habilita controle do Gateway. Sem systemd de usuário disponível ou com configuração XDG personalizada, ofereça execução temporária em vez de habilitar outro mecanismo de inicialização.

`apply` cria uma venv privada, baixa wheels pelo pip com a dependência direta fixada em `bridge/requirements.txt` (não é um lock com hashes das transitivas), copia somente módulos necessários e requisitos, valida o perfil, gera uma única identidade TLS e publica o estado sem substituir destino existente. Repetir com as mesmas opções não recria o vínculo; pode retomar o serviço próprio parado. Opções diferentes são recusadas. O kit não migra estados, troca aparelho ou atualiza código instalado.

| Artefato | Finalidade |
| --- | --- |
| `~/.local/share/hermes-manager/` | `venv/`, `app/bridge/`, recibo privado `install.json` e `pending/` apenas durante a preparação. |
| `~/.local/state/hermes-manager/` | Configuração, banco, certificado, chave e convite de uso único. Nunca copiar a pasta. |
| `~/.config/systemd/user/hermes-manager.service` | Só com `--persist`: unidade de usuário e link em `default.target.wants/`, recarga das unidades de usuário e início da ponte. Não ativa linger nem garante execução após logout. |

### Claude: antes de vincular o celular

Depois de `apply`, **antes de indicar o convite**, leia [a política de atribuição por sessão](../bridge/PROVIDERS.md). O Hermes pode não saber se uma requisição saiu da assinatura ou de uma chave paga. Pergunte ao proprietário se pode confirmar o uso exclusivo da assinatura na rota direta do perfil, incluindo auxiliares e subagentes. Não assuma que usar Claude ou importar leituras confirme isso. Se não souber ou houver mistura, prossiga sem declarar. Com confirmação inequívoca, siga o comando `estimates.py` documentado ali. O TTL da escrita em cache só pode ser declarado se conhecido. Não tente acrescentar a declaração depois da primeira sincronização.

Após o vínculo, ofereça as leituras de 5 horas e semanal, de forma independente. No Codex público, use a entrada manual. No Claude, ofereça entrada manual ou a `statusLine` do Claude Code. Para **gerar a sugestão** sem alterar as configurações do dono:

```sh
APP="$HOME/.local/share/hermes-manager"
"$APP/venv/bin/python" -IB "$APP/app/bridge/plan.py" --state "$HOME/.local/state/hermes-manager" --provider anthropic --suggest
```

Não envie os caminhos privados para terceiros. Explique a alteração e solicite autorização separada antes de configurar o Claude Code. Se já existir outra `statusLine`, não a sobrescreva. Não colete credenciais. Explique que as leituras só aparecem quando o Claude Code as fornece, e que o percentual por conversa exige calibração e validação com atividade suficiente. Não mantenha o agente gerando chamadas para acelerar a calibração.

### Comprovar e recuperar

- `status` testa a conexão TLS 1.3 **local**, confere o certificado da ponte e a recusa de uma solicitação sem autenticação. Não usa o convite. `tls=true` não garante a rota pelo telefone. Para o serviço, exija também `service=true` e `enabled=true`.
- `paired` confirma o vínculo, `synced` o marco da primeira sincronização. `collection` distingue espera, coleta atual, parcial ou atrasada. Após nova atividade, aguarde cerca de cinco minutos e sincronize novamente. `plan_sample` se refere à semana e `five_hour_sample` à janela curta ainda não renovada. Nenhum deles confirma que a última leitura seja recente. Para saldo, siga [as fontes do plano](../bridge/PROVIDERS.md) com `~/.local/share/hermes-manager/venv/bin/python` e o `plan.py` em `app/bridge/` do mesmo ambiente. Claude Code não é configurado pelo kit: qualquer ajuste de `statusLine` requer proposta e aprovação separadas.
- `gerenciado`: comece com `status`. `externo`: não execute `apply` nem `rollback`; use o `doctor` da instalação original confiável. Outra instalação em caminho personalizado pode não ser detectada: confirme com o dono. Não encerre processos desconhecidos.
- `incompleto_ou_externo`, `falha_pip` ou `falha_setup`: não improvise instalações. Se houver recibo deste kit e aprovação para recuperar, use `python3 -IB bridge/agent_setup.py rollback --approve`. Uma preparação incompleta própria é isolada em `~/.local/share/hermes-manager.incomplete-…` sem apagar dados; não use nenhum convite dessa pasta. Resolva a causa e refaça o diagnóstico. Na ausência de recibo válido, pare para revisão local.
- Com estado publicado, o mesmo `rollback` retira **apenas a persistência própria**, conferindo identidade, conteúdo e destino do link. Preserva ambiente, dados, convite e vínculo; não para processos manuais nem revoga acessos. Para retomar sem persistência, use `serve` após aprovação. Não apague estado, chaves ou cópias de segurança.
- `ativacao_falhou_servico_retirado`: o kit retirou o serviço recém-criado e preservou o estado. `servico_incerto_revisar`, unidade alterada, código divergente ou interrupção: não presuma que a ponte parou. Não transfira o convite. Consulte `status` com o pacote original, informe o impedimento sem logs e peça revisão local. Não force remoção, não modifique unidades de terceiros e não troque configurações para contornar o erro.
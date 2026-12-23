# Adicionar um aparelho sem substituir o principal

Use este fluxo só para aparelhos **do mesmo dono**. Um adicional lê todo o histórico que a ponte expõe ao principal, inclusive os títulos habilitados. Não é uma conta separada. Não pode autorizar outro aparelho, alterar o início da coleta, consultar recibos de comandos nem reiniciar o Gateway. O principal conserva o controle que já tinha. Não desinstale o app, não limpe dados, não copie chaves e não volte a usar `setup`, `apply` ou o convite inicial.

## Ponte pública (`hermes-manager`)

Use a ponte **1.4.1 deste código** no computador, com a primeira sincronização v2 do principal concluída. Um APK com o fluxo `pair` → `authorize-read` → `sync` já é compatível. Não é necessário atualizar o principal. Antes de gerar um convite, confirme o funcionamento do principal e da conexão TLS. Se usa a variante **Pace 1.5.0**, vá à [seção específica](#pace-150).

- Instalação manual anterior compatível: com autorização para a breve interrupção, pare **só a ponte**. Preserve o código anterior e faça um backup SQLite consistente, privado e verificável (API de backup do SQLite, não copie apenas o arquivo principal em WAL). Inicie `serve` do novo kit verificado com o mesmo usuário, estado, fonte e opções de controle, conforme [instalação manual](SETUP.md). Confira `report`, a versão em Gateway e a sincronização no principal. Não há importação nem recriação de tabelas de acesso.
- Se o kit assistido já instalou esta versão, use o Python de `~/.local/share/hermes-manager/venv/bin/python` e o `manager.py` de `~/.local/share/hermes-manager/app/bridge/`. Não sobrescreva uma instalação gerenciada antiga: o recibo valida os arquivos exatos. Não há atualização automática desse kit. Uma troca para execução manual exige retirar primeiro a persistência com o kit original, conforme [recuperação](AGENTE.md), preservando o estado.

Na raiz do kit público manual, use o Python da ponte. Se o estado não for o padrão, passe `--state /caminho/absoluto` antes da ação.

```bash
.venv/bin/python -IB bridge/manager.py invite
.venv/bin/python -IB bridge/manager.py devices
.venv/bin/python -IB bridge/manager.py revoke ID
```

1. Autorize apenas o novo aparelho na rede privada além dos já autorizados (TCP 38443). Confira o relógio dos dois lados. No computador, `invite` retorna o ID aleatório, o caminho de `device-<id>.json` e o vencimento em segundos Unix. Anote o ID junto ao nome do aparelho em local privado. Não publique a saída.
2. **Só o dono** transfere esse arquivo por canal privado ao novo aparelho. Não abra, cole, registre ou envie no chat. No app ainda sem vínculo, toque em **Escolher arquivo de vínculo**, escolha o arquivo em até **10 minutos** e sincronize. Se necessário, desbloqueie o aparelho e sincronize outra vez. O cadastro usa as duas chaves próprias do Android Keystore. Não reutilize o arquivo em outro celular.
3. Confira `devices`: `pending` aguarda uso; `expired` não pode iniciar um vínculo; `paired` já reservou a chave do aparelho e aguarda a assinatura do leitor; `active` confirma o leitor, **não** a última sincronização. Confira o histórico nos dois aparelhos e o controle desativado no adicional. Remova as cópias do convite inclusive no computador. Se o cadastro for inesperado ou não puder confirmar quem o usou, revogue o ID imediatamente.
4. Para cancelar ou remover **só aquele adicional**, substitua `ID` pelo identificador completo em `revoke`. Confirme que ele sumiu de `devices`. Se aparecer `cleanup_required`, a autorização foi removida mas a cópia local do arquivo precisa de revisão. Revogar bloqueia novas requisições, inclusive a próxima página de uma imagem em cache; não cancela uma resposta já autorizada nem apaga dados locais. Remova também o acesso desse aparelho na rede. O principal não aparece nesta lista e não pode ser revogado por esses comandos.

Limite de 16 adicionais, incluindo convites pendentes e vencidos: revogue os que não usa. Quem obtém o convite antes do uso pode ocupá-lo; o prazo limita o resgate, não a validade do aparelho já pareado. O arquivo é criado exclusivamente com modo 0600. O banco guarda o resumo SHA-256 do segredo aleatório, não o segredo. O registro `pace_meta.devices_v1` surge no primeiro convite, vinculado ao proprietário e à época existentes. Não altera `phone`, `read_key`, salt, época, recibos ou histórico. As transações serializam o resgate e o vínculo do leitor. Uma confirmação perdida permite repetir o pareamento com a mesma chave durante o prazo, antes de concluir o leitor. Não há troca silenciosa de leitor.

## Pace 1.5.0

A distribuição anterior com `entrega/ponte.py` usa outro instalador, outro coletor e `~/.local/state/hermes-pace`. **Não aponte o `manager.py` público para esse banco.** Para essa variante há um adaptador de fontes offline, não um instalador automático. Exige o pacote original 1.5.0 íntegro, de procedência confirmada, e o SHA-256 confiável do **manifesto `SHA256SUMS`** daquela instalação. Não derive a confiança apenas dos arquivos recebidos. A saída continua privada, fora deste repositório. Não envie o pacote anterior nem o gerado ao GitHub.

No computador, use Python 3.11+ com `cryptography`, sem sudo. `ORIGINAL` é a pasta absoluta do código original, não a de dados. `PIN` é o hash do manifesto aprovado. `NOVO` é um caminho absoluto ainda inexistente sob uma pasta privada. O ensaio executa código do kit confiável com HOME descartável, credenciais sintéticas e sem serviço real.

```bash
python3 -IB tools/check_pace150.py "$ORIGINAL" "$PIN"
python3 -IB tools/check_pace150.py "$ORIGINAL" "$PIN" --wal
python3 -IB tools/pace150.py "$ORIGINAL" "$PIN" "$NOVO"
bash "$NOVO/Atualizar.sh" conferir
```

O candidato local **1.5.1** é exclusivo para uma unidade 1.5.0 gerenciada, ativa, habilitada em `default.target.wants`, sem modificações locais, com a primeira sincronização v2 concluída. Não use `manual`, `desativar` nem os atalhos do pacote anterior. O ensaio usa a API TLS real da ponte antiga, o coletor novo e SQLite descartável; substitui systemd, identificação do processo, endereço da rede e Gateway. Não prova uma troca real de serviço.

Confira o código, o manifesto, a unidade original, o modo de controle e a ausência de pedidos pendentes. Só com autorização de manutenção execute `bash "$NOVO/Atualizar.sh" instalar` (somente leitura para todos); se o principal **já** tinha controle e o dono autorizou preservá-lo, acrescente `--allow-restart`. Isso troca o serviço da ponte, com breve indisponibilidade, e usa o backup privado e o ensaio do instalador original. Não reinicia o Gateway. Verifique versão, serviço, coleta, histórico e principal antes de convidar.

Durante a troca:

- A reserva de escrita SQLite (`BEGIN IMMEDIATE`) vem **antes** da última conferência de pedidos e continua até confirmar a parada da unidade. O bloqueio da pasta, sozinho, não bloqueia o controle remoto antigo. Uma operação pendente ou recente impede a troca. Leituras podem prosseguir durante o ensaio; gravações concorrentes podem expirar. Se um pedido perder a resposta, consulte o mesmo recibo, sem reenviar o comando.
- O backup local inclui material sensível. O ensaio compara o conteúdo das linhas, não só contagens, antes de parar. Não reescreve o banco vivo para migrar as chaves. A coleta normal continua sujeita à retenção original; a troca não congela a evolução do histórico nem restaura backups.
- A unidade é trocada por renomeação atômica sem apagar o vínculo de habilitação. Enquanto houver registro de transição, a candidata não aceita controle nem novos vínculos. `READY=1` não confirma coleta: exige-se também recibo gravado na transação da coleta completa, com PID e `InvocationID` da unidade atual, cobertura válida e leitura recente. A espera pela coleta é de até 75 segundos, além de operações de E/S e verificações de serviço. Isso não atesta a saúde de cada fonte opcional, do Gateway nem do celular.
- Em falha, confira primeiro o estado: a troca tenta recuperar o serviço anterior e seu controle original. Se a recuperação ficou pendente, após identificar a causa e com autorização, execute `bash "$NOVO/Atualizar.sh" recuperar` no **mesmo candidato**. Não apague o registro de transição. Uma porta ainda ocupada, um arquivo alheio, identidade divergente, escritor ocupado ou estado incerto podem impedir a recuperação automática. Não mate terceiros nem force a porta. Interrupção abrupta, falha do sistema ou perda de energia exigem reconciliação: o bloqueio SQLite dura apenas enquanto o processo existe. Se a unidade voltou, valide a coleta anterior separadamente.

Para esta variante, use `python3 -IB "$NOVO/devices.py" invite`, `devices` ou `revoke ID` com o Python compatível. Siga os mesmos passos de transferência e confirmação acima. Nunca execute esses comandos contra a versão antiga ainda ativa.

## Reversão

Revogue os adicionais e convites que não devem voltar. Na ponte pública, com o serviço parado, volte ao código anterior verificado, **sem restaurar um banco antigo sobre dados novos**. No Pace, depois de uma troca concluída, use `bash "$NOVO/Atualizar.sh" reverter` com a candidata ativa em janela autorizada. Esse comando mantém o modo de controle atual, volta ao código 1.5.0 verificado e não restaura dados. Se a atualização já recuperou o serviço anterior, não repita a troca. Confirme a identidade do serviço, o histórico e o vínculo principal. A versão anterior ignora os adicionais; se não foram revogados, voltam a funcionar ao retomar o código novo. Uma restauração de backup pode desfazer revogações: mantenha o acesso bloqueado na rede até reconciliar os IDs.

# Hermes Manager 1.0.0

Primeira versão pública. O APK assinado inclui o Chronos-3 Mini e exige Android 11 ou superior. O código interno do Android (`versionCode 15`) é maior que o das prévias privadas. Quem instalou a prévia 2.3.0-rc2 precisa baixar a versão 1.0.0 manualmente: o verificador antigo compara os nomes e não percebe a mudança de numeração. Instale por cima da prévia assinada pelo mesmo distribuidor, sem apagar os dados ou refazer o vínculo.

Para uma instalação nova, use o **APK no telefone** e o **ZIP de fontes no Hermes do computador**. [Configuração assistida](AGENTE.md) · [Instalação manual](SETUP.md).

### Destaques

- O Hermes pode preparar a ponte no seu computador a partir do pacote verificado. A tela de vínculo copia um pedido para o agente. A aprovação da instalação e o transporte do convite são seus.
- O modo Claude pode estimar a parcela da franquia usada por sessão. Os preços de referência servem de pesos, não de cobrança. A escala é aprendida no próprio ambiente e requer validação. Veja [método e limitações](../bridge/PROVIDERS.md).
- [Ajustes → Atualizações](UPDATES.md) compara a versão instalada à última versão estável publicada no GitHub. Não instala APKs.

### Outras mudanças

- Detalhe de sessão com resumo, consulta dos intervalos e apelido local.
- Calendário com escala ligada à paleta e borda pontilhada nos dias parciais. Gráfico por hora acompanha a métrica e os filtros da lista.
- Pareamento com computador próprio, escolha do provedor no setup e modo de atividade sem assinatura. A integração experimental com Claude Code depende de leituras semanais que o próprio cliente fornece; não é uma API de faturamento.

### Limites conhecidos

- Um computador Linux, um perfil principal do Hermes e um aparelho por vínculo. Não há migração automática de chaves, troca de conta no mesmo histórico nem suporte testado a todos os fabricantes de Android.
- O relógio do gráfico usa o deslocamento UTC do telefone ao iniciar o processo. Para fusos fracionários, usa UTC. Não reconstrói mudanças históricas de horário de verão. Consulte o deslocamento em Ajustes → Computador vinculado.
- A primeira medição não permite conhecer o gasto anterior. Leituras muito espaçadas, mudanças de ciclo e dados incompletos podem impedir uma previsão. Um registro manual isolado não alimenta uma curva contínua. As porcentagens por sessão dependem de atribuição disponível e não são calculadas a partir de uma simples divisão dos tokens.
- A consulta do Gateway depende do serviço disponível no computador. A autenticação do celular não altera as permissões do usuário do sistema operacional.

### Como testar

1. Em um aparelho de teste, faça uma instalação nova e um vínculo privado. Confira a primeira sincronização, bloqueio de um segundo telefone e persistência após fechar e reabrir. Faça também uma atualização sobre a versão anterior, sem desinstalar.
2. Gere atividade no uso normal e compare os totais por métrica e faixa horária. Confira um dia sem dados, um parcial e um completo, tema claro e escuro e fonte grande. Abra uma sessão, expanda os dados secundários, feche e verifique se a seleção permaneceu.
3. No modo Anthropic, verifique uma sessão real que forneça a janela semanal e outra que não a forneça. Quando a janela estiver ausente, o app não deve indicar 0% usado nem reaproveitar o limite de cinco horas. Verifique o estado offline e o retorno da rede.
4. Confira a assinatura do APK e os hashes da publicação. Não publique informações do ambiente de compilação, convites ou evidências com dados particulares.
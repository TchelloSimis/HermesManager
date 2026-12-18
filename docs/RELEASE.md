# Hermes Manager 1.2.1

Bridge: 1.2.0

O aplicativo Android continua usando `br.com.tchello.pace` e agora usa `versionCode 18`. Instale por cima da versão anterior assinada pelo mesmo distribuidor. Não desinstale o app, não apague seus dados e não refaça o vínculo.

### O que mudou

- **Gráficos:** use a pinça para ampliar e arraste para percorrer o tempo. Um toque seleciona um ponto sem abrir outra tela. Dois toques restauram a escala.
- **Atividade:** a data fica entre as setas. Toque nela para mudar de período. Toque de novo na hora selecionada para voltar ao dia inteiro. O filtro de origem só aparece quando muda o resultado.
- **Conversas:** abra a ficha em qualquer janela para comparar o principal e os subagentes identificados, sem somar duas vezes o mesmo uso. As [estimativas por janela](ATTRIBUTION.md) são independentes; na falta de atribuição, consulte os contadores.
- **Renovações:** o app separa os trechos antes e depois de uma recuperação de saldo. Não compra, ativa ou consome créditos. [Critérios](RESETS.md).
- **Gateway:** o aviso de atualização compara a versão instalada da ponte com a mais atual. Pontes antigas sem número de versão são identificadas sem inventar um número. [Como funciona](UPDATES.md).

Aparelhos vinculados continuam aceitando imagens V2 anteriores. O detalhe por subagente e as novas leituras de 5 horas dependem de uma ponte compatível. O instalador não substitui automaticamente instalações existentes.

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

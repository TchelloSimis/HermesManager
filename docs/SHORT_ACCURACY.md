# Precisão prospectiva da janela de 5 h

O diário é local, separado da semana e da série recebida. Começa vazio: importar 70 dias de leituras **não** importa previsões nem permite reconstruí-las para medir erro. A estatística descreve apenas as emissões avaliáveis deste aparelho, não a precisão esperada para todos os períodos.

## O que entra no diário

Com o plano de 5 horas aberto e uma leitura recente, o app tenta sincronizar com a ponte logo após cada virada de bloco de cinco minutos. Aguarda o fim de interações e diálogos. Não instala serviço em segundo plano, não consulta o provedor e não cria leituras. Com o app fechado, a ponte pode continuar registrando saldos, mas não há novas emissões do celular. Ao reabrir, outra sincronização pode conferir previsões já registradas.

- Depois de uma sincronização completa e confirmada (inclusive confirmação sem mudança), o worker gera o plano. Antes de gravar, confere `epoch`, provedor, ausência de transferência pendente e igualdade da imagem local com as leituras usadas na inferência. A abertura do cache, uma sincronização incompleta ou offline podem **ler** os erros, mas não emitem previsões para o diário.
- `short_issued` guarda origem `t`, consumo original em bits, renovação, hora efetiva de emissão `issued_at` após inferência e validação, horizonte `h` em minutos, alvo `due = t + 60*h`, fonte por ponto, saldo central e saldo linear. Guarda só pares do motor com os dois valores válidos. A referência linear usa os seis deltas anteriores de 5 min e respeita o piso de saldo zero. Nenhum valor é recalculado para a avaliação.
- Uma emissão por `(t,h)`: vence a primeira, inclusive se mais tarde for invalidada. A leitura tem no máximo 300 s na emissão; o alvo deve preceder a renovação. O prazo de +5 min exige emissão no primeiro minuto, com pelo menos 240 s de antecedência. Para os demais, a antecedência mínima é de 300 s. O horizonte parte da leitura, não da emissão.
- A troca da imagem completa descarta o diário se a série desaparecer e exclui registros de outra origem. As proteções V2 contra troca de vínculo permanecem. A poda usa a mesma janela inclusiva de **70 dias** da série de 5 h, pela origem, sem alterar o recibo da ponte por expiração apenas local.

## Como comparar

1. Para cada emissão, usar a primeira observação em `[due, due + 300 s]`, nunca uma leitura posterior escolhida pelo erro. Aceitar somente leituras disponíveis até o relógio de avaliação, anteriores à renovação e do mesmo ciclo. Exigir origem idêntica e caminho contínuo: buckets UTC consecutivos, deltas de 150 a 450 s, consumo sem queda, sem atravessar um limite esgotado. Não interpolar.
2. Antes da troca atômica, comparar a imagem anterior à nova. Remoções, mudanças e inserções retroativas (instante já coberto pela coleta anterior) invalidam em definitivo os pares afetados, incluindo os seis deltas do controle e a primeira leitura de desfecho. Uma leitura nova de um período ainda não sincronizado pode validar uma emissão antiga; uma correção não pode resgatar um par. Não é possível detectar revisões que nunca foram observadas pelo aparelho.
3. Em ordem de origem, por horizonte, aceitar a próxima janela apenas se começar no instante da leitura de desfecho anterior ou depois dele. `count` conta pares aceitos e `cycles` conta [ciclos observados distintos](RESETS.md), inclusive quando a renovação não mudou. Para ambos os métodos, calcular a média de `abs(saldo previsto − saldo observado)` em pontos percentuais **nos mesmos pares**. Um horizonte sem par não aparece. `mae` é o erro do plano, `baseline` o da referência linear. A seleção de uma previsão no gráfico mostra o erro do prazo correspondente quando disponível.

## Teste sintético

`AccuracyChecks.run(this)` é chamado pelo executor Android depois de `ShortSyncChecks.run(this)`. Usa transação com rollback em `finally`, relógio fixo e saídas Mini sintéticas. Verifica emissão, duplicatas, erro pareado, sobreposição, ciclos, limites de tolerância, alterações/retroatividade da imagem e retenção. Não mede precisão real.

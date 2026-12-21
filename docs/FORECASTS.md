# Previsão semanal

A origem é a última leitura do plano. A ficha mostra o saldo previsto para 6, 24, 48, 72 e 96 horas e para o instante **imediatamente anterior à renovação**, se houver suporte. Se a projeção terminar antes, o destaque é o último ponto disponível. Prazos coincidentes aparecem uma vez. A janela de 5 h tem [motor próprio](FIVE_HOUR.md).

## Dados e fontes

- `Pace.context()` usa 336 intervalos horários, pelo menos 96 observados e as últimas seis horas contínuas. Lacunas antigas ficam ausentes, não viram consumo zero. Sem contexto ou sem o ativo local, não se executa Mini. A saída semanal do Chronos-3 Mini tem **três** linhas, para 6, 24 e 48 h. Não há inferência ONNX para 72 h, 96 h ou o restante da semana.
- `Pace.forecast` exige cinco janelas completas da mesma duração e horário. Considera até 90 dias, com meia-vida de 14 dias, menor peso para outro tipo de dia (útil/fim de semana) e semelhança de carga recente quando disponível. Usa o deslocamento fixo de `Pace.REPORT_OFFSET`, sem reconstruir mudanças de horário de verão.
- `Projection.weekly` combina P10, P50 e P90 da demanda acumulada em pontos percentuais. Em cada um dos três prazos, faz a média simples dos quantis correspondentes se ambas as fontes forem válidas; aceita o Mini sozinho (inclusive em 24 h) ou somente o histórico. Não usa âncoras posteriores à renovação. A rota local não depende de instalar o modelo. Pesos iguais são uma heurística, não uma vantagem comprovada em dados individuais.
- `Projection.make` mantém cada quantil pelo menos no patamar da âncora anterior. Entre âncoras, os incrementos seguem a fração de consumo observada em cinco ou mais janelas comparáveis com demanda agregada positiva. Sem perfil, permanecem apenas os pontos sustentados. Não há interpolação linear de taxas nem passagem por [cortes de série](RESETS.md): mudanças de prazo, quedas do contador, silêncio após o limite ou intervalos maiores que 15 minutos invalidam a comparação.

## Depois da última âncora

`Projection.extend` inicia 201 trajetórias determinísticas na distribuição da última âncora, sem criar caudas além dos extremos previstos. Sem âncora, pode começar na leitura com demanda futura zero e usar apenas trajetórias pessoais. Cada bloco de até 24 h exige pelo menos cinco janelas históricas válidas para aquela duração; o último bloco é truncado na renovação. Cada trajetória acumula os incrementos de uma janela sorteada por bloco. Os quantis são dos **totais das trajetórias**, não somas de quantis horários. O primeiro bloco sem suporte encerra a extensão. A reamostragem entre dias não modela toda a dependência de dias consecutivos. A faixa é experimental, não uma garantia de cobertura.

Sem âncoras ou dias suficientes, a previsão inicial usa no máximo um bloco observado de 1, 3 ou 6 h e exige três exemplos recentes disjuntos, dois com consumo. Não repete esse bloco pela semana.

## Contrato e conferência

- `Main.horizons` contém os cinco prazos; `Main.q` continua com três âncoras brutas. `Main.forecast.future` é um mapa por segundo Unix de `[P10, P50, P90]` de **demanda**, sem teto no saldo. Para obter a faixa de saldo, subtraia P90 e P10 de `p.left` nessa ordem, com piso zero. `riskAt` marca o primeiro ponto sustentado em que P90 alcança o saldo; zero significa ausência de cruzamento observado, não garantia até o fim. O mapa pode ser esparso. `usual` é uma referência separada.
- `Projection.weekly` preenche `sources` nos marcos alcançados e no último ponto: `personal-v2`, `chronos-3-mini@452ad96b913e2b78`, combinação de ambos, sufixo `projection-v2:monotone` em correções ou `projection-v2:dias-semelhantes` em trajetórias. A rota provisória conserva `projection-v210:recent-…`. `Projection.make` continua disponível para âncoras externas sem proveniência.
- Após sincronização bem-sucedida, `Journal.issue` guarda a primeira emissão por origem e prazo, com fonte, faixa e saldo mediano projetado. Exige leitura de até 15 minutos e alvo futuro **estritamente anterior** à renovação. A renovação é limite visual, não alvo de aferição: uma nova leitura já pode pertencer ao próximo ciclo.
- `ForecastSheet` compara com a primeira leitura entre o alvo e seis minutos depois, verificando origem, saldo, prazo de renovação e continuidade por `Pace.span`. Mostra erro absoluto médio do saldo em p.p. e contagem sem sobreposição por prazo, separando previsões iniciais. O histórico de erros do prazo pode incluir versões anteriores da estratégia. Não mede a cobertura da faixa.

Regressão JVM: `ForecastRegression.hybrid` chama `HybridTest.main` com saídas sintéticas; não comprova inferência no aparelho. `ProjectionTest`, `CounterTest`, `EarlyTest`, `ColdStartV2` e `ScaleTest` exercitam os limites do histórico e da curva.

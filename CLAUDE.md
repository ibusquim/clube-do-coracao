## Decisões de custo e desempenho (não mudar sem medir)

O site vai ao ar em hospedagem gratuita, então banda e processamento são limitados. Estas escolhas são intencionais:

- **Feeds lidos só no servidor, a cada 2 min** (`NewsService`, `news.refresh-ms`). O custo é fixo (6 feeds a cada 2 min), não cresce com o número de visitantes. Nunca buscar feeds a cada requisição do usuário.
- **Notícias em memória, substituídas a cada atualização** (`bySource`). A memória não cresce (~230 notícias). Não acumular notícias em memória: histórico antigo exige banco (issue #4).
- **API paginada** (`GET /api/news?source=&offset=&limit=`, máximo `MAX_LIMIT = 50`). Não devolver a lista inteira: antes eram ~140 KB por visita (~40 KB com gzip); a primeira página tem ~2 KB com gzip.
- **Gzip ligado** em `application.properties` (`server.compression.*`).
- **Front: "Carregar mais" busca 12 por vez; a atualização automática busca só a primeira página a cada 2 min** (`REFRESH_MS` em `index.html`, igual ao intervalo do servidor). Não diminuir o intervalo nem re-buscar tudo o que já foi carregado.
- **Placares (`MatchService`, `GET /api/jogos`)**: o servidor lê a API pública da ESPN (não oficial, sem chave; mês atual e o próximo de cada campeonato em `MatchService.LEAGUES`, hoje 8 campeonatos = 16 chamadas; o mês passado, para a aba Resultados, é lido uma vez por mês = mais 8) a cada 30 s **só** quando há jogo ao vivo ou começando em até 15 min; fora disso, a cada 10 min. O front busca a cada 30 s só com a aba visível e na página Jogos (a home não mostra jogos). Resposta limitada a `MAX_LIMIT = 50` jogos. "Onde assistir" não vem na ESPN para jogos brasileiros. Tabelas (`GET /api/tabelas`, página Campeonatos): lidas da ESPN a cada 10 min (`matches.tables-ms`), uma chamada por campeonato (a Copa do Brasil não tem tabela), e guardadas em memória. Temporadas passadas (as 9 anteriores, `MatchService.SEASONS`) não mudam: cada uma é lida da ESPN só na primeira vez que alguém a abre e fica em memória (no máximo 63 tabelas pequenas); só temporadas da lista podem ser pedidas.
- **Voltar no tempo é limitado** ao que os feeds trazem (em geral 20 a 100 notícias por site). Isso é esperado, não é bug.
- **Fotos bloqueadas** (Gazeta Esportiva e Trivela bloqueiam hotlink; ESPN não envia foto) mostram o logo da fonte (`static/logos/`, cópia local: o site pode bloquear até o logo) e a chamada "Ler a matéria no <site>". Fonte nova precisa de logo em `static/logos/` e no mapa `LOGOS` do `index.html`. O carrossel da home testa as fotos no navegador e mostra primeiro as que carregam. Não fazer proxy das imagens pelo servidor: contorna a proteção do site e gasta nossa banda.

## graphify

This project has a knowledge graph at graphify-out/ with god nodes, community structure, and cross-file relationships.

Rules:
- When graphify-out/graph.json exists, use the graph before your first grep, search or source-file read for a codebase question, and put this rule in every subagent prompt that explores code. For a precise structural lookup, run a terse `file:line` command — `graphify def NAME`, `graphify callers NAME` / `graphify callees NAME` (add `--depth 3` for callers of callers), `graphify chain FROM TO`, `graphify importers FILE`, `graphify tests NAME`, or `graphify outline FILE`; `callers` already cross-checks with rg, so do not grep again to confirm. Use `graphify query "<question>"` for a broad question about how a feature spans files. Read raw files only for the lines these commands point to. Use `graphify path "<A>" "<B>"` for relationships and `graphify explain "<concept>"` for focused concepts. When the answer is under a Markdown heading, `graphify section "<heading>"` prints that section's text, so the .md need not be opened. These return a scoped subgraph, usually much smaller than GRAPH_REPORT.md or raw grep output.
- If graphify-out/wiki/index.md exists, use it for broad navigation instead of raw source browsing.
- Read graphify-out/GRAPH_REPORT.md only for broad architecture review or when query/path/explain do not surface enough context.
- After modifying code, run `graphify update .` to keep the graph current (AST-only, no API cost).
- A committed graphify-out/graph.json is rewritten whole on every build, so a large diff to it in a pull request is expected. Do not flag it as churn or suggest skipping the graph rebuild or its hooks.

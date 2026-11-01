
# Modelagem de Classes — Clube do Coração

Este documento apresenta as principais classes inicialmente previstas para o projeto Clube do Coração.

A modelagem poderá ser modificada conforme o desenvolvimento avançar e novas necessidades forem identificadas.

## 1. Usuário

Representa uma pessoa cadastrada na plataforma.

Responsabilidades:
- Armazenar os dados do usuário.
- Identificar o usuário dentro do sistema.
- Manter informações relacionadas ao seu apoio a um time.

Informações inicialmente previstas:
- Identificador.
- Nome.
- E-mail.
- Senha.

## 2. Time

Representa um clube de futebol disponível na plataforma.

Responsabilidades:
- Armazenar as informações do clube.
- Identificar cada time dentro do sistema.
- Permitir a associação de usuários como apoiadores.

Informações inicialmente previstas:
- Identificador.
- Nome.
- Sigla.

Observação: inicialmente, os times serão previamente cadastrados no sistema.

## 3. Apoio

Representa o vínculo entre um usuário e o time que ele escolheu apoiar.

Responsabilidades:
- Registrar qual usuário apoia determinado time.
- Identificar o time apoiado.
- Permitir a transferência do apoio quando o usuário escolher outro time.

Informações inicialmente previstas:
- Identificador.
- Usuário.
- Time apoiado.
- Data do apoio.

## 4. Relacionamentos iniciais

- Um usuário pode possuir apenas um apoio ativo.
- Um time pode possuir vários usuários apoiadores.
- Cada apoio pertence a um único usuário e a um único time.

## 5. Observações

Esta é uma modelagem inicial e conceitual.

As classes, atributos, métodos e relacionamentos poderão sofrer alterações conforme as regras de negócio forem implementadas.

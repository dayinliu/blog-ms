"""Only for the local blog-ms Compose fixture. Run without arguments to preview."""
import argparse
import json
from pathlib import Path
import subprocess

HERE = Path(__file__).resolve().parent
MYSQL = ['docker', 'exec', '-i', 'blog-ms-mysql-1', 'sh', '-c',
         'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" exec mysql -uroot --default-character-set=utf8mb4 -BN article_db']
FIXTURES = [(2, 3, '1798297650040'), (3, 5, '1798297833959'), (4, 8, '1798299911512'),
            (6, 11, '1798300015226'), (8, 14, '1798300070754'), (9, 17, '1798302205419')]


def query(sql):
    result = subprocess.run(MYSQL, input=sql.encode(), stdout=subprocess.PIPE, check=True)
    return result.stdout.decode().splitlines()


def value(text):
    return "CONVERT(0x" + text.encode().hex() + " USING utf8mb4) COLLATE utf8mb4_general_ci"


def apply_sql(articles):
    # Use an exact fixture identity. A previous run is recognized by its local receipt.
    statements = []
    for aid, uid, suffix in FIXTURES:
        statements.append(f"""
INSERT INTO changes
SELECT id, 'OFFLINE' FROM article
WHERE id={aid} AND author_id={uid} AND author_name='author_a_{suffix}'
  AND title='多用户博客升级实战 v2e2e{suffix}' AND deleted=0 AND status='PUBLISHED' FOR UPDATE;
""")
    for i, item in enumerate(articles):
        title, summary, content, cover, category = (value(item[k]) for k in
                                                     ('title', 'summary', 'content', 'cover', 'category'))
        # Later rows have older timestamps, so API order matches the collection.
        statements.append(f"""
SET @published = NOW() - INTERVAL {i} MINUTE;
INSERT INTO article(title,summary,content,cover_url,author_id,author_name,category_id,
                    status,published_at,created_at)
SELECT {title},{summary},{content},{cover},u.id,u.username,c.id,'PUBLISHED',@published,@published
FROM user_db.user u JOIN article_category c ON c.name={category}
WHERE u.id=1 AND u.username='admin'
  AND NOT EXISTS (SELECT 1 FROM article WHERE author_id=1 AND title={title} AND deleted=0);
SET @added = ROW_COUNT(), @aid = LAST_INSERT_ID();
INSERT INTO changes SELECT @aid,'NEW' WHERE @added=1;
""")
        for tag in item['tags']:
            v = value(tag)
            statements.append(f"""
INSERT INTO article_tag(name) SELECT {v} WHERE @added=1
ON DUPLICATE KEY UPDATE id=id;
INSERT INTO article_tag_rel(article_id,tag_id)
SELECT @aid,id FROM article_tag WHERE name={v} AND @added=1;
""")
    return ''.join(statements)


def undo_sql(records):
    # Preserve edited entries and any new interactions. Never physically delete rows.
    sql = []
    for aid, action, version, fingerprint in records:
        if action not in ('NEW', 'OFFLINE') or len(fingerprint) != 64:
            raise ValueError('Unexpected receipt')
        target = 'REMOVE' if action == 'NEW' else 'PUBLISHED'
        expected = 'PUBLISHED' if action == 'NEW' else 'OFFLINE'
        sql.append(f"""
INSERT INTO changes SELECT id,'{target}' FROM article a
WHERE id={int(aid)} AND deleted=0 AND status='{expected}' AND version={int(version)}
  AND {FINGERPRINT}={value(fingerprint)} FOR UPDATE;
""")
    return ''.join(sql)


FINGERPRINT = "SHA2(JSON_ARRAY(a.title,a.summary,a.content,a.cover_url,a.author_id,a.category_id,a.published_at),256)"

# Same event shape as ArticleServiceImpl.buildEvent. The existing relay updates search.
SYNC = """
UPDATE article a JOIN changes x ON x.id=a.id
SET a.status=IF(x.op='REMOVE','OFFLINE',x.op), a.deleted=(x.op='REMOVE'),
    a.version=a.version+1, a.updated_at=NOW()
WHERE x.op<>'NEW';

INSERT INTO article_sync_outbox(article_id,routing_key,payload_json)
SELECT a.id, IF(a.status='PUBLISHED','article.published','article.deleted'),
 JSON_OBJECT('action',IF(a.status='PUBLISHED','PUBLISHED','DELETED'),
 'id',a.id,'title',a.title,'summary',a.summary,'content',a.content,'coverUrl',a.cover_url,
 'authorId',a.author_id,'authorName',a.author_name,'authorNickname',u.nickname,'authorAvatar',u.avatar_url,
 'categoryId',c.id,'categoryName',c.name,
 'tags',COALESCE((SELECT JSON_ARRAYAGG(t.name) FROM article_tag_rel r
                  JOIN article_tag t ON t.id=r.tag_id WHERE r.article_id=a.id),JSON_ARRAY()),
 'publishedAt',DATE_FORMAT(a.published_at,'%Y-%m-%dT%H:%i:%s'),
 'updatedAt',DATE_FORMAT(a.updated_at,'%Y-%m-%dT%H:%i:%s'))
FROM changes x JOIN article a ON a.id=x.id
LEFT JOIN user_db.user u ON u.id=a.author_id LEFT JOIN article_category c ON c.id=a.category_id;
"""


def transaction(changes, commit=False):
    return f"""
CREATE TEMPORARY TABLE changes(id BIGINT PRIMARY KEY, op VARCHAR(16));
START TRANSACTION;
{changes}
{SYNC}
SELECT a.id,x.op,a.version,{FINGERPRINT} FROM changes x JOIN article a ON a.id=x.id ORDER BY a.id;
{'COMMIT' if commit else 'ROLLBACK'};
"""


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--apply', type=Path, metavar='NEW_RECEIPT')
    mode.add_argument('--undo', type=Path, metavar='RECEIPT')
    args = parser.parse_args()
    if args.undo:
        records = json.loads(args.undo.read_text(encoding='utf8'))
        rows = query(transaction(undo_sql(records), True))
        print(f'Restored/withdrawn {len(rows)} rows. Skipped {len(records)-len(rows)} changed or absent rows.')
        return

    articles = json.loads((HERE / 'articles.json').read_text(encoding='utf8'))
    sql = apply_sql(articles)
    if not args.apply:
        # A read-only preview avoids consuming MySQL AUTO_INCREMENT values.
        print('Proposed articles:', len(articles), 'Fixture IDs:', [f[0] for f in FIXTURES])
        print('Currently published:', query("SELECT COUNT(*) FROM article WHERE status='PUBLISHED' AND deleted=0;"))
        return

    if query("SELECT COUNT(*) FROM user_db.user WHERE id=1 AND username='admin';"
             "SELECT COUNT(*) FROM article_category WHERE name IN ('技术','旅行','生活');") != ['1', '3']:
        raise SystemExit('Expected local admin and built-in categories.')
    with args.apply.open('x', encoding='utf8') as receipt:
        rows = query(transaction(sql, True))
        json.dump([line.split('\t') for line in rows], receipt, indent=2)
    print('Changed rows:', len(rows), 'Receipt:', args.apply)


if __name__ == '__main__':
    main()
